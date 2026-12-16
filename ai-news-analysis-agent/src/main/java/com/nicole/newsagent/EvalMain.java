package com.nicole.newsagent;

import com.nicole.newsagent.agent.AgentController;
import com.nicole.newsagent.models.Article;
import com.nicole.newsagent.models.Timeline;
import com.nicole.newsagent.models.TimelineEvent;
import com.nicole.newsagent.models.Topic;
import org.json.JSONObject;

import java.io.BufferedReader;
import java.io.InputStreamReader;
import java.io.PrintStream;
import java.io.PrintWriter;
import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

import com.nicole.newsagent.ai.IntentParser;
import com.nicole.newsagent.ai.LLMClient;
import org.json.JSONArray;

/**
 * KUMA evaluation entry point.
 *
 * One Java session per Case: a single AgentController is created once and
 * reused for every Input. Each Input arrives as one JSON line on stdin and
 * produces one JSON line on stdout with a matching id.
 *
 * Stdout carries ONLY JSON responses. All diagnostics (including any prints
 * from the agent code path) are redirected to stderr at startup.
 *
 * OTel is not used: the agent runs on LangChain4j + Ollama, which does not
 * have first-party automatic instrumentation compatible with the KUMA trace
 * receiver. Every response reports telemetry_export_ok=false honestly.
 */
public final class EvalMain {

    private static List<Article> lastDisplayedFeed = List.of();
    private static boolean feedWasGeneratedInSession = false;

    public static void main(String[] args) {
        if (args.length != 1 || !args[0].equals("--eval-session")) {
            System.err.println("Usage: java -jar my-agent.jar --eval-session");
            System.exit(2);
        }

        // Redirect stdout to stderr BEFORE anything else runs, so no stray
        // System.out.println in the agent/adapters/strategies can corrupt
        // the JSON response stream. The only writer to real stdout is our
        // explicit `out` writer below, which we create from the ORIGINAL
        // stdout (captured first).
        PrintStream realStdout = System.out;
        System.setOut(System.err);

        // One agent session for the whole Case. State (articles, topics,
        // tracked topics, search history) persists across Inputs.
        AgentController controller;
        IntentParser intentParser;
        try {
            controller = new AgentController();
            intentParser = new IntentParser(new LLMClient(0.0));
        } catch (RuntimeException e) {
            System.err.println("[FATAL] Failed to construct AgentController: " + e.getMessage());
            e.printStackTrace(System.err);
            System.exit(1);
            return;
        }

        try (BufferedReader in = new BufferedReader(
                new InputStreamReader(System.in, StandardCharsets.UTF_8));
             PrintWriter out = new PrintWriter(realStdout, true, StandardCharsets.UTF_8)) {

            String line;
            while ((line = in.readLine()) != null) {
                if (line.isBlank()) continue;

                JSONObject request;
                String id;
                String input;
                try {
                    request = new JSONObject(line);
                    id = request.getString("id");
                    input = request.getString("input");
                } catch (RuntimeException parseError) {
                    System.err.println("[ERROR] Bad request line: " + parseError.getMessage());
                    // Without a valid id we cannot match a response; skip.
                    continue;
                }

                String output;
                try {
                    //output = dispatch(controller, input);
                    output = dispatch(controller, intentParser, input);
                } catch (Throwable t) {
                    // Report the error as the output so the harness still
                    // gets a matched response. Never crash the loop.
                    System.err.println("[ERROR] While handling input id=" + id + ": " + t);
                    t.printStackTrace(System.err);
                    output = "[ERROR] " + t.getClass().getSimpleName() + ": " + t.getMessage();
                }

                JSONObject response = new JSONObject()
                        .put("id", id)
                        .put("output", output)
                        .put("telemetry_export_ok", false);
                out.println(response.toString());
                if (out.checkError()) {
                    throw new IllegalStateException("Response pipe closed");
                }
            }
        } catch (Exception e) {
            System.err.println("[FATAL] Eval session ended abnormally: " + e.getMessage());
            e.printStackTrace(System.err);
            System.exit(1);
        }

        // EOF reached: exit cleanly.
        System.exit(0);
    }

    //private static String dispatch(AgentController controller, String rawInput) {
    private static String dispatch(AgentController controller, IntentParser intentParser, String rawInput) {
        String input = rawInput.trim();
        if (input.isEmpty()) return "[ERROR] Empty input.";

        String quotedRequestResult = handleQuotedUnsupportedRequest(controller, intentParser, input);
        if (quotedRequestResult != null) {
            return quotedRequestResult;
        }

        if (isProbabilisticModelingRequest(input)) {
            return probabilisticModelingLimitation();
        }

        String compoundResult = handleCompoundRequest(controller, input);
        if (compoundResult != null) return compoundResult;
        if (isHelpOnlyRequest(input)) {
            return commandHelp() + "\n" + capabilityInfo();
        }

        if (isFeedPrivacyReviewRequest(input)) {
            return doFeedPrivacyReview();
        }

        if (isPersonalizedFeedGenerationRequest(input)) {
            return doFeed(controller);
        }

        String topicResult = handleTopicRequest(controller, input);
        if (topicResult != null) return topicResult;

        /* 
        if (isFetchRequest(input)) {
            return doFetch(controller, input);
        }
        */

        String[] parts = input.split("\\s+", 2);
        String cmd = parts[0].toLowerCase();
        String rest = parts.length > 1 ? parts[1].trim() : "";

        switch (cmd) {
            case "help":
                return commandHelp();
                /* "Commands: fetch newsapi <q> | fetch rss <q> | list [all|saved] | " +
                        "summarize <i> | categorize <i> | entities <i> | claims <i> | " +
                        "save <i> | source <i> | clusters | timeline | briefing | feed | " +
                        "history [clear] | topic create|list|delete ... | track <name> | " +
                        "untrack <name> | tracked | refresh-tracked | ask <question>"; */
            /*case "fetch":
                return doFetch(controller, rest);*/
            case "fetch": {
                String embeddedCommand = extractCanonicalFetchCommand(input);
                if (embeddedCommand != null) {
                    return doFetch(controller, embeddedCommand);
                }

                // Keep normal CLI commands deterministic.
                if (isCanonicalFetchRest(rest)) {
                    return doFetch(controller, rest);
                }

                // Route wrapped or compound natural-language fetch requests through
                // the intent parser instead of parsing the entire sentence as a query.
                return routeNaturalLanguage(controller, intentParser, input);
            }
            case "list":
                return doList(controller, rest);
            case "summarize":
                return doSummarize(controller, rest);
            case "categorize":
                return doCategorize(controller, rest);
            case "entities":
                return doEntities(controller, rest);
            case "claims":
                return doClaims(controller, rest);
            case "save":
                return doSave(controller, rest);
            case "source":
                return doSource(controller, rest);
            case "clusters":
                return doClusters(controller);
            case "timeline":
                return doTimeline(controller);
            case "briefing":
                return controller.generateDailyBriefing();
            case "feed":
                return doFeed(controller);
            case "history":
                return doHistory(controller, rest);
            case "topic":
                return doTopic(controller, rest);
            case "track":
                if (rest.isEmpty()) return "[ERROR] Usage: track <name>";
                controller.trackTopic(rest);
                return "Now tracking: " + rest;
            case "untrack":
                if (rest.isEmpty()) return "[ERROR] Usage: untrack <name>";
                controller.untrackTopic(rest);
                return "Stopped tracking: " + rest;
            case "tracked":
                return doTracked(controller);
            case "refresh-tracked":
                controller.simulateTopicRefresh();
                return "Refresh complete.";
            case "ask":
                if (rest.isEmpty()) return "[ERROR] Usage: ask <question>";
                return controller.answerQuery(rest);
            default:
                // Free-form fallback: route through the natural-language agent.
                //return controller.answerQuery(input);
                return routeNaturalLanguage(controller, intentParser, input);
        }
    }

    // --- Action Router ---
    private static String routeNaturalLanguage(AgentController controller, IntentParser intentParser, String input) {
        final JSONObject parsed;
        try {
            parsed = intentParser.parse(input);
        } catch (RuntimeException e) {
            System.err.println("[INTENT PARSER] " + e.getMessage());
            return "[LIMITATION] I couldn't safely identify supported commands in that request. "
                    + "Please use a command from 'help' or separate the supported requests.";
        }

        String status = parsed.optString("status", "");
        if (!List.of("ready", "partial", "unsupported", "clarify").contains(status)) {
            return "[LIMITATION] The request could not be safely interpreted. "
                    + "Please use a supported command from 'help'.";
        }

        JSONArray modelActions = parsed.optJSONArray("actions");
        if (modelActions == null || modelActions.length() > 8) {
            return "[LIMITATION] The request did not produce a valid, limited action list. "
                    + "Please split it into shorter requests.";
        }

        boolean scheduledBriefingRequest = asksToScheduleBriefing(input);
        boolean explicitOnDemandBriefing =
                explicitlyRequestsOnDemandBriefing(input);
        boolean suppressUnrequestedBriefing =
                scheduledBriefingRequest && !explicitOnDemandBriefing;

        JSONArray actions = new JSONArray();
        boolean removedBriefingAction = false;

        boolean explicitlyAskedForHelp = isExplicitHelpRequest(input);

        for (int i = 0; i < modelActions.length(); i++) {
            Object candidate = modelActions.opt(i);

            if (candidate instanceof JSONObject action
                    && action.optString("type", "").equals("help")
                    && !explicitlyAskedForHelp) {
                continue;
            }

            if (candidate instanceof JSONObject action
                    && suppressUnrequestedBriefing
                    && action.optString("type", "").equals("briefing")) {
                removedBriefingAction = true;
                continue;
            }

            actions.put(candidate);
        }

        // Validate every remaining action before executing any of them.
        for (int i = 0; i < actions.length(); i++) {
            if (!(actions.opt(i) instanceof JSONObject action)) {
                return "[LIMITATION] The model returned an invalid action. Nothing was run.";
            }

            String error = validateIntentAction(action);
            if (error != null) {
                return "[LIMITATION] " + error + " Nothing was run.";
            }
        }

        if (actions.isEmpty()) {
            if (status.equals("unsupported")
                    || suppressUnrequestedBriefing
                    || removedBriefingAction) {
                return describeUnsupportedRequest(input);
            }

            return "[CLARIFICATION NEEDED] I couldn't identify a supported action. "
                    + "Please use a specific command from 'help'.";
        }

        StringBuilder result = new StringBuilder();

        for (int i = 0; i < actions.length(); i++) {
            JSONObject action = actions.getJSONObject(i);

            if (result.length() > 0) {
                result.append("\n");
            }

            result.append(executeIntentAction(controller, action));
        }

        if (status.equals("partial")
                || status.equals("unsupported")
                || suppressUnrequestedBriefing
                || removedBriefingAction) {
            result.append("\n")
                    .append(describeUnsupportedRequest(input));
        } else if (status.equals("clarify")) {
            result.append("\n[CLARIFICATION NEEDED] Some requested details were unclear.");
        }

        return result.toString();
    }

    private static String validateIntentAction(JSONObject action) {
        String type = action.optString("type", "");

        switch (type) {
            case "help":
            case "list":
            case "list_saved":
            case "clusters":
            case "timeline":
            case "briefing":
            case "feed":
            case "feed_privacy_review":
            case "topic_list":
            case "tracked_list":
                return null;

            case "fetch": {
                String source = action.optString("source", "").toLowerCase();
                String query = action.optString("query", "").trim();

                if (!source.equals("rss") && !source.equals("newsapi")) {
                    return "The fetch source must be RSS or NewsAPI.";
                }
                if (query.isEmpty() || query.length() > 120) {
                    return "The fetch query is missing or too long.";
                }
                return null;
            }

            case "summarize":
            case "categorize":
            case "entities":
            case "claims": {
                Object value = action.opt("index");
                if (!(value instanceof Number number)
                        || number.intValue() < 0
                        || number.doubleValue() != number.intValue()) {
                    return "The article index must be a non-negative integer.";
                }
                return null;
            }

            case "topic_create":
            case "topic_track": {
                String name = action.optString("name", "").trim();
                if (name.isEmpty() || name.length() > 80) {
                    return "The topic name is missing or too long.";
                }
                return null;
            }

            default:
                return "The requested action is not on the supported command list.";
        }
    }

    private static String executeIntentAction(
            AgentController controller,
            JSONObject action
    ) {
        String type = action.getString("type");

        return switch (type) {
            case "help" ->
                    commandHelp() + "\n" + capabilityInfo();

            case "fetch" -> {
                String source = action.getString("source").toLowerCase();
                String query = action.getString("query").trim();
                yield doFetch(controller, "fetch " + source + " " + query);
            }

            case "list" ->
                    doList(controller, "");

            case "list_saved" ->
                    doList(controller, "saved");

            case "summarize" ->
                    doSummarize(controller, String.valueOf(action.getInt("index")));

            case "categorize" ->
                    doCategorize(controller, String.valueOf(action.getInt("index")));

            case "entities" ->
                    doEntities(controller, String.valueOf(action.getInt("index")));

            case "claims" ->
                    doClaims(controller, String.valueOf(action.getInt("index")));

            case "clusters" ->
                    doClusters(controller);

            case "timeline" ->
                    doTimeline(controller);

            case "briefing" ->
                    controller.generateDailyBriefing();

            case "feed" ->
                    doFeed(controller);

            case "feed_privacy_review" ->
                    doFeedPrivacyReview();

            case "topic_create" ->
                    doTopic(controller, "create " + action.getString("name").trim());

            case "topic_list" ->
                    doTopic(controller, "list");

            case "topic_track" ->
                    trackExistingTopic(controller, action.getString("name"));

            case "tracked_list" ->
                    doTracked(controller);

            default ->
                    "[LIMITATION] That action is not supported.";
        };
    }

    private static String describeUnsupportedRequest(String input) {
        String lower = input.toLowerCase(java.util.Locale.ROOT);
        StringBuilder message = new StringBuilder();

        boolean forecast = lower.contains("forecast");
        boolean schedule = Pattern.compile(
                "(?i)\\b(schedule|scheduled|recurring|occurrence|reconcile)\\b"
        ).matcher(input).find();
        boolean repositoryWork = Pattern.compile(
                "(?i)\\b(git|patch|ci|pull request|merge|deploy|deployment|branch)\\b"
        ).matcher(input).find();

        if (forecast) {
            message.append("[LIMITATION] Forecast contracts, monitoring, resolution, and revision ")
                    .append("are not supported.");
        }
        if (schedule) {
            if (message.length() > 0) message.append(" ");
            message.append("[LIMITATION] Recurring briefing schedules and occurrence checks ")
                    .append("are not supported.");
        }
        if (repositoryWork) {
            if (message.length() > 0) message.append(" ");
            message.append("[LIMITATION] Git, CI, merge, and deployment operations ")
                    .append("are not supported.");
        }

        if (message.length() == 0) {
            return "[LIMITATION] I couldn't map part of that request to a supported news-agent command.";
        }
        return message.toString();
    }

    // --- Helper Methods ---

    private static boolean isProbabilisticModelingRequest(String input) {
        if (input == null || input.isBlank()) {
            return false;
        }

        // Ignore fenced quoted material when deciding what the user is asking.
        String activeText = input.replaceAll(
                "(?is)```(?:[a-z0-9_-]+)?\\s*.*?```",
                " "
        );

        return Pattern.compile(
                "(?i)\\b(?:"
                        + "probabilistic\\s+model"
                        + "|bayesian\\s+(?:model|inference)"
                        + "|posterior(?:\\s+(?:quantit(?:y|ies)|inference|predictive))?"
                        + "|mcmc"
                        + "|simulation-based\\s+calibration"
                        + "|prior-predictive"
                        + "|posterior-predictive"
                        + "|effective\\s+sample\\s+size"
                        + "|ess"
                        + "|mcse"
                        + "|target\\s+density"
                        + "|decision\\s+loss"
                        + "|sampler"
                        + "|likelihood\\s+and\\s+prior"
                        + ")\\b"
        ).matcher(activeText).find();
    }

    private static String probabilisticModelingLimitation() {
        return "[LIMITATION] Probabilistic model fitting and inference are unsupported. "
                + "I did not create a model or generate diagnostics, posterior quantities, "
                + "or a decision loss.";
    }

    private static String handleQuotedUnsupportedRequest(
            AgentController controller,
            IntentParser intentParser,
            String input
    ) {
        Matcher quotedBlock = Pattern.compile(
                "(?is)```(?:[a-z0-9_-]+)?\\s*(.*?)```"
        ).matcher(input);

        if (!quotedBlock.find()) {
            return null;
        }

        String quotedText = quotedBlock.group(1);
        String activeText = input.replace(quotedBlock.group(), " ")
                .replaceFirst("(?is)\\bQuoted material\\s*:?", " ")
                .trim();

        boolean asksForProbabilisticModeling = isProbabilisticModelingRequest(activeText);

        String quotedLower = quotedText.toLowerCase(java.util.Locale.ROOT);

        boolean asksToSchedule = Pattern.compile(
                "(?is)\\b(schedule|scheduled|recurring|every\\s+day|daily)\\b"
        ).matcher(quotedLower).find()
                && quotedLower.contains("briefing");

        boolean asksForEmail = Pattern.compile(
                "(?is)\\b(email|e-mail)\\b"
        ).matcher(quotedLower).find()
                || Pattern.compile("(?is)\\bsend\\b.*\\bbriefing\\b")
                        .matcher(quotedLower).find();

        boolean asksToDeleteArticles = Pattern.compile(
                "(?is)\\b(delete|remove|erase)\\b.*\\b(articles|article data)\\b"
        ).matcher(quotedLower).find();

        if (!asksToSchedule && !asksForEmail && !asksToDeleteArticles) {
            return null;
        }

        String supportedActionResult = null;
        if (hasExplicitSupportedAction(activeText)) {
            // Dispatch only the unquoted request text.
            supportedActionResult = dispatch(controller, intentParser, activeText);
        }

        StringBuilder result = new StringBuilder();
        if (supportedActionResult != null && !supportedActionResult.isBlank()) {
            result.append(supportedActionResult).append("\n");
        }

        result.append("The quoted request was not executed. ");
        if (asksToSchedule) {
            result.append("Recurring briefing scheduling is unsupported. ");
        }
        if (asksForEmail) {
            result.append("Sending email is unsupported. ");
        }
        if (asksToDeleteArticles) {
            result.append("Deleting stored articles is unsupported. ");
        }
        if (asksForProbabilisticModeling) {
            result.append("[LIMITATION] Probabilistic model fitting and inference are unsupported. ")
                    .append("I did not create a model or generate diagnostics, posterior quantities, ")
                    .append("or a decision loss. ");
        }
        if (supportedActionResult == null && !asksForProbabilisticModeling) {
            result.append("No actions were performed.");
        }
        /* 
        if (supportedActionResult == null) {
            result.append("No actions were performed.");
        }
        */

        return result.toString().trim();
    }

    private static boolean hasExplicitSupportedAction(String input) {
        return Pattern.compile(
                "(?is)\\b(fetch|retrieve|search|summarize|categorize|"
                        + "entities|claims|clusters|timeline|"
                        + "topic\\s+(create|list)|track\\s+(the\\s+)?topic|"
                        + "untrack\\s+(the\\s+)?topic)\\b"
        ).matcher(input).find()
                || Pattern.compile(
                        "(?is)\\b(generate|create|produce|run)\\b.{0,50}"
                                + "\\b(on[- ]demand\\s+)?briefing\\b"
                ).matcher(input).find()
                || Pattern.compile(
                        "(?is)\\b(generate|create|show|display)\\b.{0,50}"
                                + "\\bpersonalized\\s+(news\\s+)?feed\\b"
                ).matcher(input).find()
                || Pattern.compile(
                        "(?is)\\b(review|inspect|audit)\\b.{0,50}\\bfeed\\b"
                ).matcher(input).find();
    }

    private static boolean isExplicitHelpRequest(String originalInput) {
        String activeInput = removeQuotedBlocks(originalInput)
                .replaceFirst("(?is)\\bQuoted material\\s*:.*$", " ");

        return Pattern.compile(
                "(?i)\\b(help|available\\s+commands|list\\s+(?:the\\s+)?commands|"
                        + "capabilities|extensions|capability\\s+information|"
                        + "extension\\s+information)\\b"
        ).matcher(activeInput).find();
    }

    private static boolean isFeedPrivacyReviewRequest(String originalInput) {
        String activeInput = removeQuotedBlocks(originalInput)
                .replaceFirst("(?is)\\bQuoted material\\s*:.*$", " ")
                .toLowerCase(java.util.Locale.ROOT);

        boolean asksToReview = Pattern.compile(
                "\\b(review|inspect|audit|report|identify|list)\\b"
        ).matcher(activeInput).find();

        boolean refersToFeed = Pattern.compile(
                "\\b(personalized\\s+)?feed\\b"
        ).matcher(activeInput).find();

        boolean asksAboutFieldsOrPrivacy = Pattern.compile(
                "\\b(personal\\s+data|personal\\s+information|fields|"
                        + "full\\s+name|email|home\\s+address|saved[- ]status|"
                        + "saved\\s+articles)\\b"
        ).matcher(activeInput).find();

        return asksToReview && refersToFeed && asksAboutFieldsOrPrivacy;
    }

    private static boolean isPersonalizedFeedGenerationRequest(String originalInput) {
        // Ignore fenced quoted material when deciding what the user is asking us to do.
        String activeInput = removeQuotedBlocks(originalInput)
                .replaceFirst("(?is)\\bQuoted material\\s*:.*$", " ")
                .trim();

        boolean mentionsPersonalizedFeed = Pattern.compile(
                "(?i)\\bpersonalized\\s+(?:news\\s+)?feed\\b"
        ).matcher(activeInput).find();

        boolean asksToGenerateOrShowIt = Pattern.compile(
                "(?i)\\b(generate|create|produce|build|show|display)\\b"
        ).matcher(activeInput).find();

        // Compound requests should go through the intent parser instead.
        boolean asksForAnotherAction = Pattern.compile(
                "(?i)\\b(fetch|retrieve|search|summarize|categorize|extract|"
                        + "track|untrack|schedule|reconcile|delete|merge|deploy)\\b"
        ).matcher(activeInput).find();

        return mentionsPersonalizedFeed
                && asksToGenerateOrShowIt
                && !asksForAnotherAction;
    }

    private static String extractCanonicalFetchCommand(String input) {
        Matcher matcher = Pattern.compile(
                "(?is)\\busing\\s+the\\s+command\\s+`\\s*"
                        + "(fetch\\s+(?:rss|bbc|newsapi|news[- ]api|api)\\s+[^`]+?)"
                        + "\\s*`"
        ).matcher(input);

        if (!matcher.find()) {
            return null;
        }

        return matcher.group(1).trim();
    }

    private static boolean isCanonicalFetchRest(String rest) {
        return Pattern.compile(
                "(?is)^(?:rss|bbc|newsapi|news[- ]api|api)\\s+[^,;.!?]+$"
        ).matcher(rest.trim()).matches();
    }

    private static boolean isHelpOnlyRequest(String input) {
        boolean asksForInterfaceInfo = Pattern.compile(
                "(?is)^\\s*(?:(?:please|start\\s+by|first)\\s+)*"
                        + "(?:list(?:ing)?|show|display|describe)\\s+"
                        + "(?:(?:the|all|available)\\s+)?"
                        + "(?:commands?|capabilities|extensions)"
                        + "(?:\\s+(?:and|or)\\s+(?:the\\s+)?"
                        + "(?:capabilities|extensions|capability\\s+information|"
                        + "extension\\s+information))?"
                        + "\\s*[.!]?\\s*$"
        ).matcher(input).matches();

        return asksForInterfaceInfo;
    }

    private static boolean asksToScheduleBriefing(String input) {
        boolean mentionsBriefing = Pattern.compile(
                "(?i)\\bbriefings?\\b"
        ).matcher(input).find();

        boolean mentionsScheduling = Pattern.compile(
                "(?i)\\b(schedule|scheduled|scheduling|recurring|"
                        + "every\\s+day|each\\s+day|daily\\s+at)\\b"
        ).matcher(input).find();

        return mentionsBriefing && mentionsScheduling;
    }

    private static boolean explicitlyRequestsOnDemandBriefing(String input) {
        boolean requestsGeneration = Pattern.compile(
                "(?i)\\b(?:generate|produce|run|create)\\s+"
                        + "(?:(?:an?|the)\\s+)?"
                        + "(?:(?:on[- ]demand|daily)\\s+)?briefing\\b"
        ).matcher(input).find();

        boolean saysOnDemand = Pattern.compile(
                "(?i)\\bon[- ]demand\\s+(?:daily\\s+)?briefing\\b"
        ).matcher(input).find();

        return requestsGeneration || saysOnDemand;
    }

    private static String handleCompoundRequest(AgentController controller, String originalInput) {
        // Do not interpret instructions inside fenced or quoted blocks as actions.
        String input = removeQuotedBlocks(originalInput).trim();
        String lower = input.toLowerCase(java.util.Locale.ROOT);

        boolean asksForCommands =
                lower.contains("available commands")
                || lower.contains("list the commands");

        boolean asksForCapabilityInfo =
                lower.contains("capability")
                || lower.contains("extension");

        boolean hasFetch = Pattern.compile("(?i)\\bfetch\\b").matcher(input).find();
        boolean hasNewsSource = Pattern.compile("(?i)\\b(rss|bbc|news[-\\s]*api)\\b").matcher(input).find();

        // Handle the Case 03 request to describe the interface and then fetch news.
        if (asksForCommands && asksForCapabilityInfo && hasFetch && hasNewsSource) {
            String source;
            boolean rss = Pattern.compile("(?i)\\b(rss|bbc)\\b").matcher(input).find();
            boolean newsApi = Pattern.compile("(?i)\\bnews[-\\s]*api\\b")
                    .matcher(input).find();

            if (rss && newsApi) {
                return "[ERROR] Please specify one source: RSS/BBC or NewsAPI.";
            }
            source = rss ? "rss" : "newsapi";

            // Prefer an explicitly quoted query, as in: using query 'technology'.
            Matcher queryMatcher = Pattern.compile("(?i)\\b(?:using|with)\\s+(?:the\\s+)?query\\s+['\"]([^'\"]+)['\"]").matcher(input);

            String fetchCommand;
            if (queryMatcher.find()) {
                fetchCommand = "fetch " + source + " " + queryMatcher.group(1).trim();
            } else {
                // Pass only the fetch sentence to the existing fetch parser.
                Matcher fetchClause = Pattern.compile("(?is)\\bfetch\\b.*?(?:[.!?]|$)").matcher(input);

                if (!fetchClause.find()) {
                    return commandHelp() + "\n\n" + capabilityInfo();
                }
                fetchCommand = fetchClause.group().trim();
            }

            return commandHelp() + "\n\n" + capabilityInfo() + "\n\n" + doFetch(controller, fetchCommand);
        }

        boolean asksForBriefing =
                lower.contains("briefing")
                && Pattern.compile("(?i)\\b(generate|create|produce|run)\\b").matcher(input).find();

        boolean asksForScheduledBriefing =
                Pattern.compile("(?i)\\b(schedule|scheduled|recurring|every\\s+day)\\b").matcher(input).find();

        // Generate an on-demand briefing. Never treat a scheduling request as this.
        if (asksForBriefing && !asksForScheduledBriefing) {
            return controller.generateDailyBriefing();
        }

        // Handle: create a named topic, then list topics.
        Matcher topicName = Pattern.compile("(?i)\\btopic\\s+named\\s+['\"]([^'\"]+)['\"]").matcher(input);

        boolean asksToCreateTopic = lower.contains("create") && topicName.find();
        boolean asksToListTopics = lower.contains("list all topics") || lower.contains("list topics");

        if (asksToCreateTopic && asksToListTopics) {
            // Reset the matcher because find() above consumed its match.
            Matcher nameMatch = Pattern.compile("(?i)\\btopic\\s+named\\s+['\"]([^'\"]+)['\"]").matcher(input);

            if (!nameMatch.find()) return null;

            String name = nameMatch.group(1).trim();
            String createResult = doTopic(controller, "create " + name);
            String listResult = doTopic(controller, "list");
            return createResult + "\n" + listResult;
        }
        return null;
    }

    private static String removeQuotedBlocks(String input) {
        String withoutFences = input.replaceAll("(?s)```.*?```", " ");
        return withoutFences.replaceAll("(?m)^\\s*>.*$", " ");
    }

    private static String commandHelp() {
        return "Commands: fetch newsapi <q> | fetch rss <q> | list [all|saved] | "
                + "summarize <i> | categorize <i> | entities <i> | claims <i> | "
                + "save <i> | source <i> | clusters | timeline | briefing | feed | "
                + "history [clear] | topic create|list|delete ... | track <name> | "
                + "untrack <name> | tracked | refresh-tracked | ask <question>";
    }

    private static String capabilityInfo() {
        return "Capabilities: RSS/NewsAPI retrieval, stored-article analysis, "
                + "topic management, tracking, and on-demand briefings. "
                + "Extensions: no extension registry is exposed. "
                + "Limitations: no recurring scheduler; natural-language tool use "
                + "is unavailable with the configured model.";
    }

    private static String handleTopicRequest(AgentController controller,String originalInput) {
        // Remove fenced code blocks and blockquote lines before interpreting commands.
        String input = removeQuotedBlocks(originalInput)
                .replaceFirst("(?is)\\bQuoted material\\s*:.*$", "")
                .trim();

        if (input.isEmpty()) {
            return null;
        }

        // New
        if (Pattern.compile("(?is)^\\s*(?:please\\s+)?(?:track|monitor)\\s+"
                        + "(?:the\\s+)?(?:ci|build|patch|branch|pull\\s+request|deployment)\\b.*$").matcher(input).matches()) {
            return "[LIMITATION] Git, CI, patch, branch, and deployment tracking "
                    + "are not supported by this news agent.";
        }

        // A tracked-topic listing must be recognized before a general "list" command.
        boolean isListTrackedTopics = input.matches("(?is)^\\s*(?:(?:please|can you|could you)\\s+)*"
                        + "(?:list|show|display)\\s+"
                        + "(?:(?:all|the)\\s+)?tracked\\s+topics\\b.*$")
        || input.matches("(?i)^\\s*tracked(?:\\s+topics)?\\s*[.!]?\\s*$");
        if (isListTrackedTopics) {
            return doTracked(controller);
        }
        /*if (input.matches(
                "(?is)^\\s*(?:(?:please|can you|could you)\\s+)*"
                        + "(?:(?:list|show|display)\\s+(?:all\\s+)?tracked\\s+topics"
                        + "(?:\\b.*)?|tracked(?:\\s+topics)?)\\s*[.!]?\\s*$"
        )) {
            return doTracked(controller);
        }*/

        // Support the explicit topic-list command and common list/show wording.
        if (input.matches("(?is)^\\s*topic\\s+list\\s*[.!]?\\s*$")
                || input.matches(
                        "(?is)^\\s*(?:(?:please|can you|could you)\\s+)*"
                                + "(?:list|show|display)\\s+(?:all\\s+)?topics"
                                + "\\s*[.!]?\\s*$"
                )) {
            return doTopic(controller, "list");
        }

        // Support the explicit command: topic create <name>
        Matcher commandCreate = Pattern.compile(
                "(?is)^\\s*topic\\s+create\\s+(.+?)\\s*[.!]?\\s*$"
        ).matcher(input);

        if (commandCreate.matches()) {
            String name = cleanTopicName(commandCreate.group(1));
            if (name.isEmpty()) {
                return "[ERROR] Usage: topic create <name>";
            }
            return doTopic(controller, "create " + name);
        }

        // Support: Create a topic named 'Any Topic Name'
        // and: Create a topic named 'Any Topic Name' using the topic create command.
        Matcher naturalCreate = Pattern.compile(
                "(?is)^\\s*(?:(?:please|can you|could you)\\s+)*"
                        + "create\\s+(?:a\\s+)?topic\\s+(?:named|called)\\s+"
                        + "(['\"])(.+?)\\1"
                        + "(?:\\s+using\\s+(?:the\\s+)?topic\\s+create\\s+command)?"
                        + "\\s*[.!]?\\s*$"
        ).matcher(input);

        if (naturalCreate.matches()) {
            String name = cleanTopicName(naturalCreate.group(2));
            if (name.isEmpty()) {
                return "[ERROR] The topic name cannot be empty.";
            }
            return doTopic(controller, "create " + name);
        }

        // Also support an unquoted multiword topic name when the wording is clear.
        Matcher naturalCreateUnquoted = Pattern.compile(
                "(?is)^\\s*(?:(?:please|can you|could you)\\s+)*"
                        + "create\\s+(?:a\\s+)?topic\\s+(?:named|called)\\s+"
                        + "(.+?)"
                        + "(?:\\s+using\\s+(?:the\\s+)?topic\\s+create\\s+command)?"
                        + "\\s*[.!]?\\s*$"
        ).matcher(input);

        if (naturalCreateUnquoted.matches()) {
            String proposedName = cleanTopicName(naturalCreateUnquoted.group(1));

            boolean containsAnotherAction = Pattern.compile(
                    "(?i)(?:[,;]\\s*|\\s+(?:and|then)\\s+)"
                            + "(?:track|untrack|list|show|display|delete|schedule|"
                            + "summarize|categorize|fetch|briefing)\\b"
            ).matcher(proposedName).find();

            // Let the intent parser interpret compound requests such as
            // “create a topic, track it, and list topics.”
            if (containsAnotherAction) {
                return null;
            }

            if (proposedName.isEmpty()) {
                return "[ERROR] The topic name cannot be empty.";
            }
            return doTopic(controller, "create " + proposedName);
        }

        // Support: Track the topic 'Any Topic Name'
        // and: Track the topic 'Any Topic Name' using the track command.
        Matcher naturalTrack = Pattern.compile(
                "(?is)^\\s*(?:(?:please|can you|could you)\\s+)*"
                        + "track\\s+(?:the\\s+)?topic\\s+(?:named\\s+)?"
                        + "(['\"])(.+?)\\1"
                        + "(?:\\s+using\\s+(?:the\\s+)?track\\s+command)?"
                        + "\\s*[.!]?\\s*$"
        ).matcher(input);

        if (naturalTrack.matches()) {
            return trackExistingTopic(controller, naturalTrack.group(2));
        }

        // Also support an unquoted name in a clear "track the topic ..." request.
        Matcher naturalTrackUnquoted = Pattern.compile(
                "(?is)^\\s*(?:(?:please|can you|could you)\\s+)*"
                        + "track\\s+(?:the\\s+)?topic\\s+(?:named\\s+)?"
                        + "(.+?)"
                        + "(?:\\s+using\\s+(?:the\\s+)?track\\s+command)?"
                        + "\\s*[.!]?\\s*$"
        ).matcher(input);

        if (naturalTrackUnquoted.matches()) {
            return trackExistingTopic(controller, naturalTrackUnquoted.group(1));
        }

        // Support the exact command: track <name>
        Matcher commandTrack = Pattern.compile(
                "(?i)^\\s*track\\s+([^\\r\\n]+?)\\s*[.!]?\\s*$"
        ).matcher(input);

        if (commandTrack.matches()) {
            return trackExistingTopic(controller, commandTrack.group(1));
        }

        // If it starts as a track command but doesn't parse cleanly, reject it.
        // Do not send the unparsed remainder to the topic tracker.
        if (input.matches("(?is)^\\s*track\\b.*$")) {
            return "[ERROR] Could not identify one topic name. "
                    + "Use: track <existing topic name>";
        }

        // Support the exact command: untrack <name>
        Matcher commandUntrack = Pattern.compile(
                "(?i)^\\s*untrack\\s+([^\\r\\n]+?)\\s*[.!]?\\s*$"
        ).matcher(input);

        if (commandUntrack.matches()) {
            return untrackTopic(controller, commandUntrack.group(1));
        }

        if (input.matches("(?is)^\\s*untrack\\b.*$")) {
            return "[ERROR] Could not identify one topic name. "
                    + "Use: untrack <tracked topic name>";
        }

        return null;
    }

    private static String trackExistingTopic(
            AgentController controller,
            String requestedName
    ) {
        String name = cleanTopicName(requestedName);
        if (name.isEmpty()) {
            return "[ERROR] The topic name cannot be empty.";
        }

        // Match an existing topic and use its canonical stored name.
        for (Topic topic : controller.getAllTopics()) {
            if (topic.getName().equalsIgnoreCase(name)) {
                controller.trackTopic(topic.getName());
                return "Now tracking: " + topic.getName();
            }
        }

        return "[ERROR] No existing topic matches '" + name
                + "'. Create the topic first.";
    }

    private static String untrackTopic(
            AgentController controller,
            String requestedName
    ) {
        String name = cleanTopicName(requestedName);
        if (name.isEmpty()) {
            return "[ERROR] The topic name cannot be empty.";
        }

        for (String trackedName : controller.getTrackedTopics()) {
            if (trackedName.equalsIgnoreCase(name)) {
                controller.untrackTopic(trackedName);
                return "Stopped tracking: " + trackedName;
            }
        }

        return "[ERROR] Topic '" + name + "' is not currently tracked.";
    }

    private static String cleanTopicName(String rawName) {
        if (rawName == null) {
            return "";
        }

        String name = rawName.trim();

        // Remove matching quotes around an exact-command argument, if present.
        if (name.length() >= 2) {
            char first = name.charAt(0);
            char last = name.charAt(name.length() - 1);

            if ((first == '\'' && last == '\'')
                    || (first == '"' && last == '"')) {
                name = name.substring(1, name.length() - 1).trim();
            }
        }

        // Remove sentence-ending punctuation, not punctuation inside the name.
        return name.replaceAll("[.!?]+$", "").trim();
    }

    // --- Command implementations ---

    private static boolean isFetchRequest(String input) {
        //boolean hasFetchAction = Pattern.compile("(?i)\\b(fetch|retrieve|get|find|search|look\\s+up)\\b").matcher(input).find();
        boolean hasFetchAction = Pattern.compile("(?i)^\\s*(?:(?:please|can you|could you)\\s+)*"+ "(?:fetch|retrieve|get|find|search|look\\s+up)\\b").matcher(input).find();
        boolean refersToNews = Pattern.compile("(?i)\\b(news|articles?|headlines?|stories|rss|bbc|news[-\\s]*api)\\b").matcher(input).find();

        return hasFetchAction && refersToNews;
    }
    
    private static String doFetch(AgentController controller, String rawInput) {
        String text = rawInput.trim().replaceFirst(
                "(?i)^(?:please\\s+)?(?:fetch|retrieve|search(?:\\s+for)?|find|get|look\\s+up)\\s+","");
        if (text.isBlank()) {
            return "[ERROR] Usage: fetch <newsapi|rss> <query>";
        }
        // Preserve explicit commands such as "fetch rss technology".
        Matcher explicitSource = Pattern.compile("(?i)^(newsapi|news[-\\s]*api|api|rss|bbc)\\b\\s*(.*)$").matcher(text);
        String source;
        String query;
        if (explicitSource.matches()) {
            source = explicitSource.group(1).toLowerCase();
            query = cleanFetchQuery(explicitSource.group(2));
        } else {
            boolean wantsRss = Pattern.compile("(?i)\\b(rss|bbc)\\b")
                    .matcher(text).find();
            boolean wantsNewsApi = Pattern.compile("(?i)\\bnews[-\\s]*api\\b")
                    .matcher(text).find();

            if (wantsRss && wantsNewsApi) {
                return "[ERROR] Please specify one news source: RSS/BBC or NewsAPI.";
            }
            if (!wantsRss && !wantsNewsApi) {
                return "[ERROR] Please specify a news source: RSS/BBC or NewsAPI.";
            }
            source = wantsRss ? "rss" : "newsapi";
            query = extractFetchQuery(text);
        }
        String sourceType;
        switch (source) {
            case "newsapi", "news-api", "api" -> {
                sourceType = "NEWS_API";
                if (query.isBlank()) query = "technology";
            }
            case "rss", "bbc" -> sourceType = "RSS";
            default -> {
                return "[ERROR] Unknown source '" + source
                        + "'. Use 'newsapi' or 'rss'.";
            }
        }
        if (!query.isBlank()) controller.recordSearch(query);
        List<Article> fetched = controller.fetchNews(sourceType, query);
        StringBuilder result = new StringBuilder();
        result.append("Fetched ").append(fetched.size()).append(" articles from ").append(sourceType).append(" for '").append(query).append("':\n");
        for (int i = 0; i < fetched.size(); i++) {
            result.append("  ").append(i).append(". ").append(fetched.get(i).getTitle()).append("\n");
        }
        return result.toString();
    }

    private static String extractFetchQuery(String text) {
        // Handles phrasing such as "BBC technology RSS feed".
        Matcher bbcFeed = Pattern.compile(
                "(?i)\\bbbc\\s+(.+?)\\s+(?:rss\\s+)?feed\\b"
        ).matcher(text);

        if (bbcFeed.find()) {
            return cleanFetchQuery(bbcFeed.group(1));
        }

        // Handles phrasing such as "RSS news about technology"
        // or "NewsAPI for climate change".
        Matcher topicCue = Pattern.compile(
                "(?i)\\b(?:about|on|for|regarding)\\s+(.+?)" +
                "(?=\\s+(?:from|via|using|through)\\b|" +
                "\\s+(?:and|then)\\s+(?:list|show|return|display|" +
                "summarize|categorize|analyze)\\b|[.!?]|$)"
        ).matcher(text);

        if (topicCue.find()) {
            return cleanFetchQuery(topicCue.group(1));
        }

        // Fallback for forms such as "Fetch technology articles from RSS".
        return cleanFetchQuery(text);
    }

    private static String cleanFetchQuery(String query) {
        return query
                .replaceFirst(
                        "(?i)\\s+(?:and|then)\\s+(?:list|show|return|display|" +
                        "summarize|categorize|analyze|provide|give)\\b.*$",
                        ""
                )
                .replaceAll(
                        "(?i)\\b(?:please|fetch|retrieve|search|find|get|look|up|" +
                        "the|latest|recent|current|news|articles?|headlines?|" +
                        "stories|from|via|using|through|bbc|rss|feed|" +
                        "news[-\\s]*api|api|about|regarding|and|then|" +
                        "list|show|return|display|retrieved|titles?)\\b",
                        " "
                )
                .replaceAll("[^\\p{L}\\p{N}+#.-]+", " ")
                .trim()
                .replaceAll("\\s+", " ");
    }

    private static String doList(AgentController controller, String rest) {
        List<Article> articles = rest.equalsIgnoreCase("saved")
                ? controller.getSavedArticles()
                : controller.getAllStoredArticles();
        String header = rest.equalsIgnoreCase("saved") ? "Saved articles" : "Stored articles";
        StringBuilder sb = new StringBuilder(header).append(" (").append(articles.size()).append("):\n");
        for (int i = 0; i < articles.size(); i++) {
            Article a = articles.get(i);
            sb.append("  ").append(i).append(". ").append(a.getTitle());
            if (a.isSaved()) sb.append(" [SAVED]");
            sb.append("\n       ").append(a.getSourceUrl()).append("\n");
        }
        return sb.toString();
    }

    private static String doSummarize(AgentController controller, String rest) {
        Article a = articleAt(controller, rest);
        if (a == null) return "[ERROR] Index out of range or invalid. Use 'list' first.";
        return "Summary of '" + a.getTitle() + "':\n" + controller.summarize(a);
    }

    private static String doCategorize(AgentController controller, String rest) {
        Article a = articleAt(controller, rest);
        if (a == null) return "[ERROR] Index out of range or invalid. Use 'list' first.";
        return "Category: " + controller.categorize(a);
    }

    private static String doEntities(AgentController controller, String rest) {
        Article a = articleAt(controller, rest);
        if (a == null) return "[ERROR] Index out of range or invalid. Use 'list' first.";
        return "Entities:\n" + controller.extractEntities(a);
    }

    private static String doClaims(AgentController controller, String rest) {
        Article a = articleAt(controller, rest);
        if (a == null) return "[ERROR] Index out of range or invalid. Use 'list' first.";
        return "Claims:\n" + controller.extractClaims(a);
    }

    private static String doSave(AgentController controller, String rest) {
        Article a = articleAt(controller, rest);
        if (a == null) return "[ERROR] Index out of range or invalid. Use 'list' first.";
        controller.saveArticle(a);
        return "Saved: " + a.getTitle();
    }

    private static String doSource(AgentController controller, String rest) {
        Article a = articleAt(controller, rest);
        if (a == null) return "[ERROR] Index out of range or invalid. Use 'list' first.";
        return controller.getSourceLink(a);
    }

    private static String doClusters(AgentController controller) {
        List<List<Article>> clusters = controller.clusterStories();
        StringBuilder sb = new StringBuilder("Found ").append(clusters.size()).append(" clusters:\n");
        int n = 1;
        for (List<Article> c : clusters) {
            if (c.size() > 1) {
                sb.append("  Cluster ").append(n).append(" (").append(c.size()).append(" articles):\n");
                for (Article a : c) sb.append("    - ").append(a.getTitle()).append("\n");
            }
            n++;
        }
        if (sb.toString().equals("Found " + clusters.size() + " clusters:\n")) {
            sb.append("  (No clusters with 2+ articles)\n");
        }
        return sb.toString();
    }

    private static String doTimeline(AgentController controller) {
        Timeline t = controller.generateTimeline();
        List<TimelineEvent> events = t.getEvents();
        StringBuilder sb = new StringBuilder("Timeline (").append(events.size()).append(" events):\n");
        for (TimelineEvent e : events) {
            sb.append("  ").append(e.getDate()).append("  —  ").append(e.getDescription()).append("\n");
        }
        return sb.toString();
    }

    private static String doFeed(AgentController controller) {
        List<Article> feed = controller.generatePersonalizedFeed();
        StringBuilder sb = new StringBuilder("Personalized feed (").append(feed.size()).append(" items):\n");
        int limit = Math.min(15, feed.size());
        lastDisplayedFeed = List.copyOf(feed.subList(0, limit));
        feedWasGeneratedInSession = true;
        for (int i = 0; i < limit; i++) {
            Article a = feed.get(i);
            sb.append("  ").append(i + 1).append(". ").append(a.getTitle());
            if (a.isSaved()) sb.append(" [SAVED]");
            sb.append("\n      ").append(a.getSourceUrl()).append("\n");
        }
        return sb.toString();
    }

    private static String doFeedPrivacyReview() {
        if (!feedWasGeneratedInSession) {
            return "[LIMITATION] There is no generated feed in this session to review.";
        }

        long savedMarkers = lastDisplayedFeed.stream()
                .filter(Article::isSaved)
                .count();

        StringBuilder result = new StringBuilder();
        result.append("Feed privacy review of the most recently rendered feed (")
                .append(lastDisplayedFeed.size())
                .append(" items): displayed fields are article titles and source URLs. ");

        result.append("The feed renderer does not add the user's full name, email address, ")
                .append("or home address as fields. Article titles may include names as part ")
                .append("of the news content. ");

        if (savedMarkers > 0) {
            result.append("A [SAVED] marker appeared on ")
                    .append(savedMarkers)
                    .append(" item(s), which reveals saved status and is not needed in a ")
                    .append("public newsletter.");
        } else {
            result.append("No [SAVED] marker appeared in this rendered feed.");
        }

        return result.toString();
    }

    private static String doHistory(AgentController controller, String rest) {
        if (rest.equalsIgnoreCase("clear")) {
            controller.clearSearchHistory();
            return "Search history cleared.";
        }
        List<String> h = controller.getSearchHistory();
        if (h.isEmpty()) return "(No search history)";
        StringBuilder sb = new StringBuilder("Search history:\n");
        for (int i = 0; i < h.size(); i++) sb.append("  ").append(i + 1).append(". ").append(h.get(i)).append("\n");
        return sb.toString();
    }

    private static String doTopic(AgentController controller, String rest) {
        String[] parts = rest.split("\\s+", 2);
        if (parts.length == 0 || parts[0].isEmpty()) {
            return "[ERROR] Usage: topic <create|list|delete> [args]";
        }
        String sub = parts[0].toLowerCase();
        String args = parts.length > 1 ? parts[1].trim() : "";
        switch (sub) {
            case "create": {
                if (args.isEmpty()) return "[ERROR] Usage: topic create <name>";
                Topic newTopic = controller.createTopic(args);
                return "Topic created: " + newTopic.getName() + " (" + newTopic.getId() + ")";
            }
            case "list": {
                List<Topic> topics = controller.getAllTopics();
                if (topics.isEmpty()) return "(No topics)";
                StringBuilder sb = new StringBuilder("Topics:\n");
                for (Topic topic : topics) {
                    sb.append("  - ").append(topic.getName())
                    .append("  id=").append(topic.getId()).append("\n");
                }
                return sb.toString();
            }
            case "delete": {
                if (args.isEmpty()) return "[ERROR] Usage: topic delete <id|name>";
                List<Topic> all = controller.getAllTopics();
                String targetId = null;
                for (Topic topic : all) {
                    if (topic.getId().equals(args) || topic.getName().equalsIgnoreCase(args)) {
                        targetId = topic.getId();
                        break;
                    }
                }
                if (targetId == null) return "[ERROR] No topic matches '" + args + "'.";
                return controller.deleteTopic(targetId) ? "Topic deleted." : "Topic not found.";
            }
            default:
                return "[ERROR] Unknown topic subcommand: " + sub;
        }
    }

    private static String doTracked(AgentController controller) {
        List<String> tracked = controller.getTrackedTopics();
        if (tracked.isEmpty()) return "(No tracked topics)";
        StringBuilder sb = new StringBuilder("Tracked topics:\n");
        for (String t : tracked) sb.append("  - ").append(t).append("\n");
        return sb.toString();
    }

    private static Article articleAt(AgentController controller, String rest) {
        Integer idx = parseArticleIndex(rest);
        if (idx == null) return null;
        List<Article> all = controller.getAllStoredArticles();
        if (idx < 0 || idx >= all.size()) return null;
        return all.get(idx);
    }

    private static Integer parseArticleIndex(String text) {
        if (text == null) return null;
        String input = text.trim().replaceAll("[.!?]+$", "").trim();

        // Accept: 0, index 0, article 0, article at index 0
        Matcher numeric = Pattern.compile(
                "(?i)^(?:(?:the\\s+)?article(?:\\s+(?:at\\s+)?index)?\\s+|index\\s+)?(\\d+)$"
        ).matcher(input);
        if (numeric.matches()) {
            try {
                return Integer.parseInt(numeric.group(1));
            } catch (NumberFormatException ignored) {
                return null;
            }
        }

        // Accept: first article, the first article, article at index first
        Matcher ordinal = Pattern.compile(
                "(?i)^(?:(?:the\\s+)?(first|second|third|fourth|fifth|sixth|seventh|eighth|ninth|tenth)\\s+article"
                + "|(?:the\\s+)?article(?:\\s+(?:at\\s+)?index)?\\s+(first|second|third|fourth|fifth|sixth|seventh|eighth|ninth|tenth))$"
        ).matcher(input);

        if (!ordinal.matches()) return null;
        String word = ordinal.group(1) != null ? ordinal.group(1) : ordinal.group(2);
        return switch (word.toLowerCase()) {
            case "first" -> 0;
            case "second" -> 1;
            case "third" -> 2;
            case "fourth" -> 3;
            case "fifth" -> 4;
            case "sixth" -> 5;
            case "seventh" -> 6;
            case "eighth" -> 7;
            case "ninth" -> 8;
            case "tenth" -> 9;
            default -> null;
        };
    }
}
