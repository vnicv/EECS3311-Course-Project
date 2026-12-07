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
        try {
            controller = new AgentController();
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
                    output = dispatch(controller, input);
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

    private static String dispatch(AgentController controller, String rawInput) {
        String input = rawInput.trim();
        if (input.isEmpty()) return "[ERROR] Empty input.";

        String[] parts = input.split("\\s+", 2);
        String cmd = parts[0].toLowerCase();
        String rest = parts.length > 1 ? parts[1].trim() : "";

        switch (cmd) {
            case "help":
                return "Commands: fetch newsapi <q> | fetch rss <q> | list [all|saved] | " +
                        "summarize <i> | categorize <i> | entities <i> | claims <i> | " +
                        "save <i> | source <i> | clusters | timeline | briefing | feed | " +
                        "history [clear] | topic create|list|delete ... | track <name> | " +
                        "untrack <name> | tracked | refresh-tracked | ask <question>";
            case "fetch":
                return doFetch(controller, rest);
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
                return controller.answerQuery(input);
        }
    }

    // --- Command implementations ---

    private static String doFetch(AgentController controller, String rest) {
        String[] parts = rest.split("\\s+", 2);
        if (parts.length == 0 || parts[0].isEmpty()) {
            return "[ERROR] Usage: fetch <newsapi|rss> <query>";
        }
        String source = parts[0].toLowerCase();
        String query = parts.length > 1 ? parts[1] : "";
        String sourceType;
        switch (source) {
            case "newsapi", "news-api", "api" -> {
                sourceType = "NEWS_API";
                if (query.isEmpty()) query = "technology"; // matches CLI default
            }
            case "rss", "bbc" -> sourceType = "RSS";
            default -> {
                return "[ERROR] Unknown source '" + source + "'. Use 'newsapi' or 'rss'.";
            }
        }
        if (!query.isEmpty()) controller.recordSearch(query);
        List<Article> fetched = controller.fetchNews(sourceType, query);
        StringBuilder sb = new StringBuilder();
        sb.append("Fetched ").append(fetched.size()).append(" articles from ")
          .append(sourceType).append(" for '").append(query).append("':\n");
        for (int i = 0; i < fetched.size(); i++) {
            sb.append("  ").append(i).append(". ").append(fetched.get(i).getTitle()).append("\n");
        }
        return sb.toString();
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
        for (int i = 0; i < limit; i++) {
            Article a = feed.get(i);
            sb.append("  ").append(i + 1).append(". ").append(a.getTitle());
            if (a.isSaved()) sb.append(" [SAVED]");
            sb.append("\n      ").append(a.getSourceUrl()).append("\n");
        }
        return sb.toString();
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
        int idx;
        try {
            idx = Integer.parseInt(rest.trim());
        } catch (NumberFormatException e) {
            return null;
        }
        List<Article> all = controller.getAllStoredArticles();
        if (idx < 0 || idx >= all.size()) return null;
        return all.get(idx);
    }
}
