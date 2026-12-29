/** The server has the same limit, for a resume and for a job description. */
export const TEXT_LIMIT = 20000;

/** Says how long a text is once it nears the limit. A maxLength would cut off a long paste without saying so. */
export default function TextLimit({ text }: { text: string }) {
  const over = text.length - TEXT_LIMIT;
  return (
    <p role="status" className={`text-sm ${over > 0 ? "text-red-800" : "text-neutral-600"}`}>
      {over > -2000 && `${text.length.toLocaleString()} of ${TEXT_LIMIT.toLocaleString()} characters.`}
      {over > 0 && ` Remove ${over.toLocaleString()} to save it.`}
    </p>
  );
}
