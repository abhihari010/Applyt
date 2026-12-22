package com.apptracker.agent;

import dev.langchain4j.invocation.InvocationParameters;
import dev.langchain4j.service.SystemMessage;
import dev.langchain4j.service.UserMessage;

public interface Assistant {

    @SystemMessage("You are a job search assistant. Answer briefly.")
    String chat(@UserMessage String message, InvocationParameters params);

}
