package com.apptracker.service;

import com.apptracker.agent.JobReader.Facts;
import com.apptracker.dto.*;

import org.springframework.stereotype.Service;
import org.jsoup.Connection;
import org.jsoup.HttpStatusException;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.jsoup.nodes.Document;
import org.jsoup.nodes.Element;
import org.jsoup.parser.Parser;
import org.jsoup.Jsoup;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;

import java.io.IOException;
import java.net.InetAddress;
import java.net.URI;
import java.net.URISyntaxException;
import java.net.UnknownHostException;
import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Objects;
import java.util.Set;
import java.util.UUID;
import java.util.function.BiConsumer;
import java.util.Optional;
import java.util.function.Function;
import java.util.function.ToIntBiFunction;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import java.util.stream.Collectors;
import java.util.stream.Stream;

@Service
public class ImportService {
    private static final Logger logger = LoggerFactory.getLogger(ImportService.class);
    private static final ObjectMapper JSON = new ObjectMapper();
    private static final int MAX_REDIRECTS = 5;
    private static final String TAKEN_DOWN_WARNING = "This job may have been taken down.";
    private static final int READ_BY_MODEL = 75;
    private static final int STRUCTURED = 90; // The site told us which field is which
    /** Anything shorter is a teaser, not a job description. */
    private static final int FULL_DESCRIPTION = 600;

    private static final Pattern GREENHOUSE = Pattern.compile("greenhouse\\.io/([\\w-]+)/jobs/(\\d+)");
    private static final Pattern GREENHOUSE_ID = Pattern.compile("[?&]gh_jid=(\\d+)");
    private static final Pattern GREENHOUSE_BOARD = Pattern.compile("greenhouse\\.io/embed/job_[\\w/]+\\?for=([\\w-]+)");
    private static final Pattern WORKABLE = Pattern.compile("^https?://apply\\.workable\\.com/([\\w-]+)/j/(\\w+)");
    private static final Pattern ORACLE = Pattern.compile(
            "^https?://([\\w.-]+\\.oraclecloud\\.com)/hcmUI/CandidateExperience/.*?sites/([\\w-]+)/.*?job/(\\w+)");
    private static final int MAX_DESCRIPTION = 20000;
    /** What sites say in place of the job. Only on a short page: real jobs can be "open until the position has been filled". */
    private static final Pattern TAKEN_DOWN = Pattern.compile("no longer (available|accepting applications|open|active|posted)"
            + "|(position|job|posting) has been (filled|closed|removed)",
            Pattern.CASE_INSENSITIVE);

    private static final String LIMIT_WARNING = "You've reached today's limit for filling in jobs with AI, so we filled in what we could. Type in the rest, or try again tomorrow.";

    private final JobTextReader textReader;

    public ImportService(JobTextReader textReader) {
        this.textReader = textReader;
    }

    public ImportResponse importApplication(UUID userId, ImportRequest importRequest) {
        String url = importRequest.getExternalSource();
        if (url != null) {
            url = url.trim();
            if (url.matches("[\\w-]+(\\.[\\w-]+)+(/.*)?")) { // Copied without the https://
                url = "https://" + url;
            }
        }

        if (!isBlank(importRequest.getText())) {
            return readPastedText(userId, url, importRequest.getText().strip());
        }

        // Security validation
        if (!isValidUrl(url)) {
            ImportResponse response = new ImportResponse();
            response.setJobUrl(url);
            response.addWarning("Invalid or unsafe URL");
            return response;
        }

        return parseWebpageData(url, importRequest.isDescriptionOnly() ? text -> Optional.of(Facts.NONE)
                : text -> textReader.read(userId, text));
    }

    private ImportResponse readPastedText(UUID userId, String url, String text) {
        ImportResponse job = new ImportResponse();
        job.setJobUrl(isValidUrl(url) ? url : null);
        job.setDescription(limit(text));
        addFacts(job, textReader.read(userId, text));
        warnAboutGaps(job);
        return job;
    }

    private static void addFacts(ImportResponse job, Optional<Facts> read) {
        if (read.isEmpty()) {
            job.addWarning(LIMIT_WARNING);
        }
        Facts facts = read.orElse(Facts.NONE);
        ImportResponse found = new ImportResponse();
        found.setCompany(facts.company());
        found.setRole(facts.role());
        found.setLocation(facts.location());
        fillMissing(job, found, facts.role().isEmpty() ? 0 : READ_BY_MODEL);
    }

    private boolean isValidUrl(String urlString) {
        try {
            // Check for valid URL
            if (urlString == null || urlString.trim().isEmpty()) {
                return false;
            }

            // Must be http or https
            if (!urlString.startsWith("http://") && !urlString.startsWith("https://")) {
                return false;
            }

            // Length check
            if (urlString.length() > 2048) {
                return false;
            }

            URI uri = new URI(urlString);
            String host = uri.getHost();

            if (host == null) {
                return false;
            }

            // Check what the host resolves to, since any public name can point at an internal address.
            // ponytail: the fetch resolves DNS again, so a rebinding attack could still slip through.
            // Pin the checked IP in the connection if this ever fetches from a network with sensitive services.
            for (InetAddress address : resolve(host)) {
                if (isInternal(address)) {
                    return false;
                }
            }

            return true;
        } catch (URISyntaxException | UnknownHostException e) {
            return false;
        }
    }

    InetAddress[] resolve(String host) throws UnknownHostException {
        return InetAddress.getAllByName(host);
    }

    private static boolean isInternal(InetAddress address) {
        if (address.isAnyLocalAddress() || address.isLoopbackAddress() || address.isLinkLocalAddress()
                || address.isSiteLocalAddress() || address.isMulticastAddress()) {
            return true;
        }
        byte[] bytes = address.getAddress();
        if (bytes.length == 4) {
            int first = bytes[0] & 0xff;
            int second = bytes[1] & 0xff;
            return first == 0 || (first == 100 && second >= 64 && second <= 127); // 0.0.0.0/8, carrier-grade NAT
        }
        return (bytes[0] & 0xfe) == 0xfc; // IPv6 unique local, fc00::/7
    }

    /**
     * Adds what the site and its job feed say. Follows redirects by hand so every hop gets the same
     * check as the original URL.
     */
    private void readJob(String url, ImportResponse job, Function<String, Optional<Facts>> model) throws IOException {
        String current = url;
        for (int hop = 0; hop <= MAX_REDIRECTS; hop++) {
            if (readFeed(current, job)) {
                job.setJobUrl(current);
                if (isComplete(job)) {
                    return;
                }
            }
            Connection.Response response = fetch(current);
            String location = response.header("Location");
            if (response.statusCode() < 300 || response.statusCode() >= 400 || location == null) {
                String type = response.contentType();
                if (type != null && !type.contains("html") && !type.contains("xml")) {
                    throw new IOException("Not a web page");
                }
                readPage(current, response.parse(), job, model);
                return;
            }
            // Some sites redirect to addresses with spaces in them.
            current = URI.create(current).resolve(location.trim().replace(" ", "%20")).toString();
            if (!isValidUrl(current)) {
                throw new IOException("Redirect to a disallowed address");
            }
        }
        throw new IOException("Too many redirects");
    }

    Connection.Response fetch(String url) throws IOException {
        return Jsoup.connect(url)
                .userAgent(
                        "Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/120.0.0.0 Safari/537.36")
                .timeout(10000)
                .maxBodySize(3 * 1024 * 1024) // Some job pages are over 1MB
                .followRedirects(false)
                .ignoreContentType(true) // Redirects often have none
                .execute();
    }

    private ImportResponse parseWebpageData(String url, Function<String, Optional<Facts>> model) {
        ImportResponse job = new ImportResponse();
        job.setJobUrl(url);
        try {
            readJob(url, job, model);
        } catch (IOException | RuntimeException e) {
            // A job feed may already have given us most of it.
            if (isBlank(job.getRole())) {
                if (e instanceof HttpStatusException status && (status.getStatusCode() == 404 || status.getStatusCode() == 410)) {
                    job.addWarning(TAKEN_DOWN_WARNING);
                    return job;
                }
                job.addWarning("Could not fetch the page. Site may block automated access or require login.");
                return job;
            }
        }
        if (!isBlank(job.getRole()) && !isBlank(job.getCompany())) {
            // "Engineer - Acme" and "Engineer at Acme"
            String withoutCompany = job.getRole().replaceFirst(
                    "(?i)\\s+(?:[-|\u2013\u2014@]|at)\\s+" + Pattern.quote(job.getCompany()) + "\\s*$", "");
            job.setRole(withoutCompany);
        }
        warnAboutGaps(job);
        if (!job.getWarnings().contains(TAKEN_DOWN_WARNING)
                && (isBlank(job.getDescription()) || job.getDescription().length() < FULL_DESCRIPTION)) {
            job.addWarning("We couldn't get the full job description. Paste it in to use resume match.");
        }
        return job;
    }

    private static void warnAboutGaps(ImportResponse job) {
        if (job.getWarnings().contains(TAKEN_DOWN_WARNING)) {
            return; // That's why the rest is missing.
        }
        if (isBlank(job.getCompany())) {
            job.addWarning("Company name not detected");
        }
        if (isBlank(job.getRole())) {
            job.addWarning("Job title not detected");
        }
        if (isBlank(job.getLocation())) {
            job.addWarning("Location not detected");
        }
    }

    private static boolean isBlank(String text) {
        return text == null || text.isBlank();
    }

    private static boolean isComplete(ImportResponse job) {
        return !isBlank(job.getCompany()) && !isBlank(job.getRole()) && !isBlank(job.getLocation())
                && !isBlank(job.getDescription());
    }

    /** Fills in only what the job doesn't have yet, so call this with the most reliable source first. */
    private static void fillMissing(ImportResponse job, ImportResponse from, int confidence) {
        if (isBlank(job.getCompany())) {
            job.setCompany(from.getCompany());
        }
        if (isBlank(job.getRole())) {
            job.setRole(from.getRole());
        }
        if (isBlank(job.getLocation())) {
            job.setLocation(from.getLocation());
        }
        if (isBlank(job.getDescription())) {
            job.setDescription(from.getDescription());
        }
        job.setConfidence(Math.max(job.getConfidence(), confidence));
    }

    /** Reads the public job feeds of sites whose pages leave things out. */
    private boolean readFeed(String url, ImportResponse job) {
        Matcher match = GREENHOUSE.matcher(url);
        if (match.find()) {
            return readGreenhouse(match.group(1), match.group(2), job);
        }
        match = WORKABLE.matcher(url);
        if (match.find()) {
            return readJson("https://apply.workable.com/api/v2/accounts/" + match.group(1) + "/jobs/" + match.group(2),
                    job, (json, found) -> {
                        found.setRole(cleanText(json.path("title").asText()));
                        List<String> places = new ArrayList<>();
                        json.path("locations").forEach(place -> places.add(
                                place(place.path("city"), place.path("region"), place.path("country"))));
                        found.setLocation(join(places));
                        found.setDescription(toPlainText(json.path("description").asText("")
                                + section("Requirements", json.path("requirements"))
                                + section("Benefits", json.path("benefits"))));
                    });
        }
        match = ORACLE.matcher(url);
        if (match.find()) {
            return readJson("https://" + match.group(1) + "/hcmRestApi/resources/latest/recruitingCEJobRequisitionDetails"
                    + "?expand=all&onlyData=true&finder=ById;Id=%22" + match.group(3) + "%22,siteNumber=" + match.group(2),
                    job, (json, found) -> {
                        JsonNode item = json.path("items").path(0);
                        found.setRole(cleanText(item.path("Title").asText()));
                        List<String> places = new ArrayList<>(List.of(item.path("PrimaryLocation").asText("")));
                        item.path("secondaryLocations").forEach(place -> places.add(place.path("Name").asText("")));
                        found.setLocation(join(places));
                        found.setDescription(toPlainText(item.path("ExternalDescriptionStr").asText("")
                                + section("Responsibilities", item.path("ExternalResponsibilitiesStr"))
                                + section("Qualifications", item.path("ExternalQualificationsStr"))));
                    });
        }
        return false;
    }

    private boolean readGreenhouse(String board, String id, ImportResponse job) {
        return readJson("https://boards-api.greenhouse.io/v1/boards/" + board + "/jobs/" + id, job, (json, found) -> {
            found.setCompany(cleanText(json.path("company_name").asText()));
            found.setRole(cleanText(json.path("title").asText()));
            found.setLocation(cleanText(json.path("location").path("name").asText()));
            found.setDescription(toPlainText(json.path("content").asText("")));
        });
    }

    /** False if the feed is down or doesn't have the job, and then the page itself is still worth reading. */
    private boolean readJson(String url, ImportResponse job, BiConsumer<JsonNode, ImportResponse> reader) {
        try {
            if (!isValidUrl(url)) {
                return false;
            }
            ImportResponse found = new ImportResponse();
            reader.accept(JSON.readTree(fetch(url).body()), found);
            if (isBlank(found.getRole())) {
                return false;
            }
            fillMissing(job, found, STRUCTURED);
            return true;
        } catch (IOException | RuntimeException e) {
            logger.info("Job feed failed: {}", e.getClass().getSimpleName());
            return false;
        }
    }

    private void readPage(String url, Document doc, ImportResponse job, Function<String, Optional<Facts>> model) {
        // Company sites often show a Greenhouse job inside their own page.
        Matcher id = GREENHOUSE_ID.matcher(url);
        Matcher board = GREENHOUSE_BOARD.matcher(doc.outerHtml());
        if (id.find() && board.find()) {
            readGreenhouse(board.group(1), id.group(1), job);
        }
        tryReaders(doc, job, List.of(this::tryJsonLdParsing, this::tryMicrodataParsing, this::tryUkgParsing));
        String pageText = mainText(doc);
        if (isBlank(job.getRole()) && (pageText.length() < 1500 && TAKEN_DOWN.matcher(pageText).find()
                || doc.select("script").stream().anyMatch(script -> script.data().contains("postingAvailable: false")))) {
            job.addWarning(TAKEN_DOWN_WARNING);
            return;
        }
        if (isBlank(job.getCompany()) || isBlank(job.getRole()) || isBlank(job.getLocation())) {
            // Before the readers below, which take the page's title apart and are often wrong.
            addFacts(job, model.apply(String.join("\n", "Address: " + url, "Page title: " + doc.title(),
                    "Site: " + Objects.toString(getMetaContent(doc, "og:site_name"), ""),
                    "Shared as: " + Objects.toString(getMetaContent(doc, "og:title"), ""), "",
                    isBlank(job.getDescription()) ? pageText : job.getDescription())));
        }
        tryReaders(doc, job, List.of(this::tryOpenGraphParsing, this::tryHtmlParsing));
        if (job.getConfidence() >= READ_BY_MODEL) {
            job.setJobUrl(url); // The job itself, not a short link that led to it
        }
        if (isBlank(job.getDescription()) || job.getDescription().length() < FULL_DESCRIPTION) {
            if (pageText.length() >= FULL_DESCRIPTION) {
                job.setDescription(pageText);
                job.addWarning("The description is the page's text, so it may have extra lines in it.");
            }
        }
    }

    private static void tryReaders(Document doc, ImportResponse job,
            List<ToIntBiFunction<Document, ImportResponse>> readers) {
        for (ToIntBiFunction<Document, ImportResponse> reader : readers) {
            ImportResponse found = new ImportResponse();
            fillMissing(job, found, reader.applyAsInt(doc, found));
        }
    }

    /** What the page says, less its menus and forms. For sites that don't mark where the description is. */
    private static String mainText(Document page) {
        Document doc = page.clone();
        doc.select("script, style, noscript, template, svg, nav, header, footer, aside, form, button, dialog, iframe,"
                + " [role=navigation], [role=dialog], [aria-hidden=true], [class*=cookie], [id*=cookie]").remove();
        Element main = doc.select("main, [role=main], article").first();
        String text = main == null ? "" : toPlainText(main.html());
        return text.length() >= FULL_DESCRIPTION ? text : toPlainText(doc.body().html());
    }

    private static String section(String heading, JsonNode html) {
        String text = html.asText("");
        return text.isBlank() || text.equals("null") ? "" : "<p>" + heading + "</p>" + text;
    }

    /** "Austin", "TX, US" and "US" make "Austin, TX, US". */
    private static String place(JsonNode... parts) {
        Set<String> words = new LinkedHashSet<>();
        for (JsonNode part : parts) {
            String text = part.isObject() ? part.path("name").asText("") : part.asText("");
            for (String word : text.equals("null") ? new String[0] : text.split(",")) {
                if (!word.isBlank()) {
                    words.add(word.trim());
                }
            }
        }
        return String.join(", ", words);
    }

    private static String join(List<String> places) {
        return places.stream().filter(place -> !isBlank(place)).distinct().collect(Collectors.joining("; "));
    }

    private int tryJsonLdParsing(Document doc, ImportResponse response) {
        for (Element script : doc.select("script[type='application/ld+json']")) {
            JsonNode job;
            try {
                job = findJobPosting(JSON.readTree(script.data()));
            } catch (IOException e) {
                continue; // A broken block shouldn't hide a good one.
            }
            if (job == null) {
                continue;
            }
            response.setRole(cleanText(job.path("title").asText(null)));
            JsonNode company = job.path("hiringOrganization");
            response.setCompany(cleanText(company.isTextual() ? company.asText() : company.path("name").asText(null)));

            List<String> places = new ArrayList<>();
            JsonNode locations = job.path("jobLocation");
            for (JsonNode location : locations.isArray() ? locations : List.of(locations)) {
                JsonNode address = location.path("address");
                String place = address.isObject()
                        ? place(address.path("addressLocality"), address.path("addressRegion"), address.path("addressCountry"))
                        : address.asText(location.asText(""));
                places.add(isBlank(place) ? location.path("name").asText("") : place);
            }
            String location = cleanText(join(places));
            response.setLocation(location.isEmpty() && job.path("jobLocationType").asText().equals("TELECOMMUTE")
                    ? "Remote" : location);

            String description = toPlainText(job.path("description").asText(""));
            // Some sites keep these out of the description.
            for (String extra : List.of("responsibilities", "qualifications", "skills")) {
                String text = job.path(extra).isTextual() ? toPlainText(job.path(extra).asText()) : "";
                if (!text.isBlank() && !description.contains(text)) {
                    description += "\n\n" + extra.substring(0, 1).toUpperCase() + extra.substring(1) + "\n" + text;
                }
            }
            response.setDescription(limit(description.strip()));
            return STRUCTURED;
        }
        return 0;
    }

    /** The posting may be the whole block, one of a list, or inside a "@graph". */
    private static JsonNode findJobPosting(JsonNode node) {
        JsonNode type = node.path("@type");
        if (type.asText().equals("JobPosting") || (type.isArray() && type.toString().contains("\"JobPosting\""))) {
            return node;
        }
        for (JsonNode child : node.isArray() ? node : node.path("@graph")) {
            JsonNode found = findJobPosting(child);
            if (found != null) {
                return found;
            }
        }
        return null;
    }

    /** The same facts as JSON-LD, written as attributes on the page. SuccessFactors and SmartRecruiters do this. */
    private int tryMicrodataParsing(Document doc, ImportResponse response) {
        Element job = doc.select("[itemtype~=schema.org/JobPosting]").first();
        if (job == null) {
            return 0;
        }
        response.setRole(cleanText(property(job, "title")));
        Element company = job.select("[itemprop=hiringOrganization]").first();
        if (company != null) {
            String name = property(company, "name");
            response.setCompany(cleanText(isBlank(name) ? content(company) : name));
        }
        List<String> places = new ArrayList<>();
        for (Element location : job.select("[itemprop=jobLocation]")) {
            String place = String.join(", ", Stream.of("addressLocality", "addressRegion", "addressCountry")
                    .map(name -> property(location, name)).filter(part -> !isBlank(part)).toList());
            places.add(isBlank(place) ? content(location) : place);
        }
        response.setLocation(cleanText(join(places)));
        response.setDescription(toPlainText(job.select("[itemprop~=^(description|responsibilities|qualifications)$]")
                .stream().map(Element::outerHtml).collect(Collectors.joining("<br>"))));
        return isBlank(response.getRole()) ? 0 : STRUCTURED;
    }

    private static String property(Element parent, String name) {
        Element element = parent.select("[itemprop=" + name + "]").first();
        return element == null ? null : content(element);
    }

    private static String content(Element element) {
        return element.hasAttr("content") ? element.attr("content") : element.text();
    }

    /** UKG (UltiPro) draws the page from a script, so the job is only in there. */
    private int tryUkgParsing(Document doc, ImportResponse response) {
        String start = "CandidateOpportunityDetail(";
        for (Element script : doc.select("script")) {
            int at = script.data().indexOf(start);
            if (at < 0) {
                continue;
            }
            try {
                JsonNode job = JSON.readTree(script.data().substring(at + start.length()));
                response.setRole(cleanText(job.path("Title").asText(null)));
                List<String> places = new ArrayList<>();
                job.path("Locations").forEach(location -> {
                    JsonNode address = location.path("Address");
                    places.add(place(address.path("City"), address.path("State").path("Name"),
                            address.path("Country").path("Name")));
                });
                response.setLocation(join(places));
                response.setDescription(toPlainText(job.path("Description").asText("")));
                return isBlank(response.getRole()) ? 0 : STRUCTURED;
            } catch (IOException e) {
                return 0;
            }
        }
        return 0;
    }

    /** Job boards put HTML in the description, sometimes escaped. Keeps the line breaks. */
    static String toPlainText(String html) {
        Document doc = Jsoup.parse(html.contains("<") ? html : Parser.unescapeEntities(html, false));
        doc.select("br, p, div, li, h1, h2, h3, h4, h5, h6").before("\n");
        String text = doc.wholeText().replaceAll("[ \\t\\r\\u00a0]+", " ").replaceAll(" ?\\n[ \\n]*", "\n").strip();
        return limit(text);
    }

    private static String limit(String text) {
        return text.length() > MAX_DESCRIPTION ? text.substring(0, MAX_DESCRIPTION) : text;
    }

    private int tryOpenGraphParsing(Document doc, ImportResponse response) {
        int fieldsFound = 0;

        // og:title
        String title = getMetaContent(doc, "og:title");
        if (title != null && !title.isEmpty()) {
            response.setRole(cleanText(title));
            fieldsFound++;
        }

        // og:site_name for company
        String siteName = getMetaContent(doc, "og:site_name");
        if (siteName != null && !siteName.isEmpty()) {
            response.setCompany(cleanText(siteName));
            fieldsFound++;
        }

        // og:description
        String desc = getMetaContent(doc, "og:description");
        if (desc != null && !desc.isEmpty()) {
            response.setDescription(toPlainText(desc));
        }

        // twitter:title as fallback
        if (response.getRole() == null || response.getRole().isEmpty()) {
            String twitterTitle = getMetaContent(doc, "twitter:title");
            if (twitterTitle != null && !twitterTitle.isEmpty()) {
                response.setRole(cleanText(twitterTitle));
                fieldsFound++;
            }
        }

        return fieldsFound > 0 ? 60 : 0;
    }

    private int tryHtmlParsing(Document doc, ImportResponse response) {
        int fieldsFound = 0;

        // Try to extract from title
        String pageTitle = doc.title();
        if (pageTitle != null && !pageTitle.isEmpty()) {
            // Common patterns: "Job Title - Company" or "Job Title | Company"
            if (pageTitle.contains(" - ")) {
                String[] parts = pageTitle.split(" - ", 2);
                response.setRole(cleanText(parts[0]));
                if (parts.length > 1) {
                    response.setCompany(cleanText(parts[1]));
                    fieldsFound++;
                }
                fieldsFound++;
            } else if (pageTitle.contains(" | ")) {
                String[] parts = pageTitle.split(" \\| ", 2);
                response.setRole(cleanText(parts[0]));
                if (parts.length > 1) {
                    response.setCompany(cleanText(parts[1]));
                    fieldsFound++;
                }
                fieldsFound++;
            } else {
                response.setRole(cleanText(pageTitle));
                fieldsFound++;
            }
        }

        // Try h1 for job title (only if not already found)
        if (response.getRole() == null || response.getRole().isEmpty()) {
            Element h1 = doc.select("h1").first();
            if (h1 != null) {
                response.setRole(cleanText(h1.text()));
                fieldsFound++;
            }
        }

        // Common ATS patterns for company (only if not already found)
        if (response.getCompany() == null || response.getCompany().isEmpty()) {
            String company = trySelectors(doc,
                    ".company-name",
                    ".employer-name",
                    "[data-company]",
                    ".topcard__org-name");
            if (company != null) {
                response.setCompany(cleanText(company));
                fieldsFound++;
            }
        }

        // Common patterns for location
        String location = trySelectors(doc,
                ".location",
                ".job-location",
                "[data-location]",
                ".topcard__flavor--bullet");
        if (location != null) {
            response.setLocation(cleanText(location));
            fieldsFound++;
        }

        return fieldsFound > 0 ? 30 : 0;
    }

    private String getMetaContent(Document doc, String property) {
        var element = doc.select("meta[property=" + property + "]").first();
        if (element == null) {
            element = doc.select("meta[name=" + property + "]").first();
        }
        return element != null ? element.attr("content") : null;
    }

    private String trySelectors(Document doc, String... selectors) {
        for (String selector : selectors) {
            try {
                var element = doc.select(selector).first();
                if (element != null) {
                    String text = element.text();
                    if (text != null && !text.trim().isEmpty()) {
                        return text.trim();
                    }
                }
            } catch (Exception e) {
                // Continue to next selector
            }
        }
        return null;
    }

    private static String cleanText(String text) {
        if (text == null)
            return "";
        return Parser.unescapeEntities(text, false).replaceAll("[\\s\\u00a0]+", " ").trim();
    }

}
