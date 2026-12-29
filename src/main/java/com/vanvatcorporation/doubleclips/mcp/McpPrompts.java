package com.vanvatcorporation.doubleclips.mcp;

import com.google.gson.JsonArray;
import com.google.gson.JsonObject;

/** Ready-made requests an AI app can show the user (MCP prompts). */
final class McpPrompts {
    private McpPrompts() {}

    static JsonObject list() {
        JsonArray all = new JsonArray();
        all.add(prompt("learn_this_project", "Learn from this project", "Studies the open project's edit and saves it as a style.", "name", "What to call the style"));
        all.add(prompt("edit_with_a_style", "Edit with a style", "Edits the open project in a style learned before.", "style", "The style's name"));
        JsonObject o = new JsonObject();
        o.add("prompts", all);
        return o;
    }

    private static JsonObject prompt(String name, String title, String description, String arg, String argDescription) {
        JsonObject a = new JsonObject();
        a.addProperty("name", arg);
        a.addProperty("description", argDescription);
        a.addProperty("required", false);
        JsonArray args = new JsonArray();
        args.add(a);
        JsonObject o = new JsonObject();
        o.addProperty("name", name);
        o.addProperty("title", title);
        o.addProperty("description", description);
        o.add("arguments", args);
        return o;
    }

    static JsonObject get(JsonObject params) {
        JsonObject args = params != null && params.has("arguments") && params.get("arguments").isJsonObject() ? params.getAsJsonObject("arguments") : new JsonObject();
        String name = McpArgs.str(params, "name", ""), text;
        if (name.equals("learn_this_project")) {
            String as = McpArgs.str(args, "name", "");
            text = "Learn how the project open in OpenEditz is edited. Read all of it with learn_project (ask for the rest while it says there is more) and look at a few frames with get_frame if that is allowed. "
                    + "Then write a guide another editor could follow with different footage: structure, rhythm, which transition, effect and animation goes where, how long and how strong, texts, colours, speed and sound. Give numbers. "
                    + "Save it with save_style" + (as.isEmpty() ? " under a fitting name" : " as \"" + as + "\"") + " and tell me in a few lines what you learned.";
        } else if (name.equals("edit_with_a_style")) {
            String style = McpArgs.str(args, "style", "");
            text = "Edit the project open in OpenEditz in " + (style.isEmpty() ? "one of my saved styles: show me list_styles and let me choose" : "my saved style \"" + style + "\"") + ". Read the style with get_style (with its clips when you need the details), "
                    + "see what the project has (get_timeline, list_media), and make the edit with the editing tools, fitted to my footage. Use batch so it is easy to undo, check the result, and tell me what you did.";
        } else return null;
        JsonObject content = new JsonObject();
        content.addProperty("type", "text");
        content.addProperty("text", text);
        JsonObject message = new JsonObject();
        message.addProperty("role", "user");
        message.add("content", content);
        JsonArray messages = new JsonArray();
        messages.add(message);
        JsonObject o = new JsonObject();
        o.add("messages", messages);
        return o;
    }
}
