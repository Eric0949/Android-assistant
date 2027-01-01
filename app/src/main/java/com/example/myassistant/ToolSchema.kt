package com.example.myassistant

import org.json.JSONArray
import org.json.JSONObject

// Shared tool declarations for the text-chat agent loop and the live voice session.
object ToolSchema {

    private var cachedAll: JSONArray? = null

    fun names(): Set<String> {
        val arr = declarations(null)
        val out = HashSet<String>()
        for (i in 0 until arr.length()) out.add(arr.optJSONObject(i)?.optString("name").orEmpty())
        return out
    }

    fun declarations(allowed: Set<String>? = null): JSONArray {
        val all = cachedAll ?: buildAll().also { cachedAll = it }
        if (allowed == null) return all
        val filtered = JSONArray()
        for (i in 0 until all.length()) {
            val obj = all.optJSONObject(i) ?: continue
            if (allowed.contains(obj.optString("name"))) filtered.put(obj)
        }
        return filtered
    }

    // Copy of the declarations for the live session. Thinking models need NON_BLOCKING tools.
    fun liveDeclarations(nonBlocking: Boolean): JSONArray {
        val all = cachedAll ?: buildAll().also { cachedAll = it }
        val out = JSONArray()
        for (i in 0 until all.length()) {
            val source = all.optJSONObject(i) ?: continue
            val copy = JSONObject(source.toString())
            if (nonBlocking) copy.put("behavior", "NON_BLOCKING")
            out.put(copy)
        }
        return out
    }

    private fun buildAll(): JSONArray {
        fun fn(name: String, desc: String, props: JSONObject, req: List<String>) = JSONObject()
            .put("name", name)
            .put("description", desc)
            .put(
                "parameters",
                JSONObject()
                    .put("type", "OBJECT")
                    .put("properties", props)
                    .put("required", JSONArray(req))
            )
        fun str(d: String) = JSONObject().put("type", "STRING").put("description", d)
        return JSONArray()
            .put(fn("generate_image", "Generate an image with Gemini and show it inside the Maple chat UI", JSONObject().put("prompt", str("Detailed image description")), listOf("prompt")))
            .put(fn("web_search", "Search the live web with Google and show the result on the user's screen", JSONObject().put("query", str("Search query")), listOf("query")))
            .put(fn("web_search_and_compare", "Search the live web for current facts, PHP prices, reviews, and multi-product comparisons, and show the result on the user's screen", JSONObject().put("query", str("Search query or products to compare")), listOf("query")))
            .put(fn("check_shop_price", "Browse inside Shopee, Lazada, or TikTok Shop to find the current price and product link of an item, and show the result on the user's screen", JSONObject().put("product", str("Product name, for example Insta360 X4")).put("store", str("Optional store: shopee, lazada, tiktok, or empty to check all")), listOf("product")))
            .put(fn("find_nearby_food", "Find nearby restaurants or food places for a craving (burger, pizza, etc.) around the user's location and show travel time", JSONObject().put("food", str("Food type, for example burger, pizza, chicken")), listOf()))
            .put(fn("find_nearby_places", "Find nearby stores or places around the user's location, including a named place like 'nearest Jollibee', and show distance, travel time, address, hours, and phone", JSONObject().put("query", str("Place name or type, for example Jollibee, motorcycle, hospital, grocery")), listOf("query")))
            .put(fn("open_and_read_chat", "Open a Messenger, Viber, or Messages SMS thread and read visible Me and Them messages", JSONObject().put("app_name", str("Messenger, Viber, or Messages")).put("sender", str("Contact name or phone number")), listOf("app_name", "sender")))
            .put(fn("send_chat_reply", "Type a reply inside the open chat based strictly on what was discussed; respects auto-reply setting and protected keyword checks", JSONObject().put("reply_text", str("Relevant reply based on the chat content")).put("user_confirmed", str("true only after the user explicitly says yes/send it; otherwise false")), listOf("reply_text")))
            .put(fn("analyze_active_maps_route", "Inspect the currently open Google Maps route and alternate ETA options in Two-wheeler mode without reopening Maps", JSONObject().put("confirm", str("true")), listOf("confirm")))
            .put(fn("pick_maps_route_in_place", "Tap an alternate route label or road name directly inside the open Google Maps screen", JSONObject().put("route_hint", str("Road name, ETA text, or faster")), listOf("route_hint")))
            .put(fn("switch_to_motorcycle_route", "Switch the open Google Maps screen to Two-wheeler motorcycle mode and enable Avoid tolls without reopening Maps", JSONObject().put("confirm", str("true")), listOf("confirm")))
            .put(fn("read_screen", "Capture a live screenshot and read TopElements and BottomElements labels and coordinates", JSONObject().put("max_items", str("60")), listOf("max_items")))
            .put(fn("open_app", "Open any installed app by name or package", JSONObject().put("package_name", str("App name")), listOf("package_name")))
            .put(fn("search_in_app", "Search inside Netflix, YouTube, Facebook, TikTok, Lazada, or Shopee", JSONObject().put("app", str("App")).put("query", str("Query")), listOf("app", "query")))
            .put(fn("operate_youtube", "Open YouTube and search or play a video by tapping the screen", JSONObject().put("action", str("open, search, or play")).put("query", str("Search term or video title")), listOf("action")))
            .put(fn("operate_spotify", "Open Spotify and search or play a song/playlist, or control playback", JSONObject().put("action", str("open, search, play, next, previous, pause")).put("query", str("Search term, song, or playlist")), listOf("action")))
            .put(fn("operate_messenger", "Open Messenger and search or open a chat thread by tapping the screen", JSONObject().put("action", str("open, search, or open_chat")).put("target", str("Contact name or search term")).put("contact", str("Contact name (alias for target)")), listOf("action")))
            .put(fn("operate_maps", "Open Google Maps and search for or navigate to a place by tapping the screen", JSONObject().put("action", str("open, search, or navigate")).put("query", str("Place or destination")).put("destination", str("Destination (alias for query)")), listOf("action")))
            .put(fn("copy_to_clipboard", "Copy text to the clipboard (defaults to the last assistant reply)", JSONObject().put("text", str("Text to copy, or empty for last reply")), listOf()))
            .put(fn("paste_from_clipboard", "Paste the clipboard text into the focused input field", JSONObject(), listOf()))
            .put(fn("open_url", "Open a web link in the browser", JSONObject().put("url", str("URL to open")).put("link", str("URL alias")), listOf()))
            .put(fn("copy_screen_text", "Copy all visible text on screen to the clipboard", JSONObject(), listOf()))
            .put(fn("close_app", "Close active or named app", JSONObject().put("app_name", str("App or empty")), listOf("app_name")))
            .put(fn("resume_last_activity", "Resume the last Netflix movie, YouTube video, or browser article", JSONObject().put("category", str("netflix, youtube, article, or any")).put("day", str("yesterday, today, or any")), listOf("category", "day")))
            .put(fn("change_maps_destination_on_screen", "Tap Google Maps UI mid-trip to type and start a new destination", JSONObject().put("destination", str("New destination")), listOf("destination")))
            .put(fn("navigate_google_maps", "Start navigation in Google Maps", JSONObject().put("destination", str("Place")), listOf("destination")))
            .put(fn("media_control", "Control playback or volume", JSONObject().put("action", str("play, pause, toggle, next, previous, volume_up, volume_down, mute")), listOf("action")))
            .put(fn("click_by_text", "Tap visible button, text, or icon description on screen", JSONObject().put("text", str("Visible text or icon label")), listOf("text")))
            .put(fn("tap_xy", "Tap exact screen coordinates in the last screenshot's pixel space (see screenshot dimensions sent with it)", JSONObject().put("x", str("X pixel in screenshot space (0..screenshotWidth)")).put("y", str("Y pixel in screenshot space (0..screenshotHeight)")), listOf("x", "y")))
            .put(fn("long_press_xy", "Press and hold at exact screen coordinates", JSONObject().put("x", str("X pixel, 0..1000 norm, or 0..1 ratio")).put("y", str("Y pixel, 0..1000 norm, or 0..1 ratio")).put("hold_ms", str("Hold time in milliseconds, default 650")), listOf("x", "y")))
            .put(fn("double_tap_xy", "Double-tap exact screen coordinates, for example to zoom in Google Maps", JSONObject().put("x", str("X pixel, 0..1000 norm, or 0..1 ratio")).put("y", str("Y pixel, 0..1000 norm, or 0..1 ratio")), listOf("x", "y")))
            .put(fn("swipe_screen", "Swipe up, down, left, or right in any app", JSONObject().put("direction", str("up, down, left, or right")), listOf("direction")))
            .put(fn("swipe_xy", "Slide one finger from a start point to an end point, for example to pan the Google Maps map", JSONObject().put("start_x", str("Start X pixel, 0..1000 norm, or 0..1 ratio")).put("start_y", str("Start Y pixel, 0..1000 norm, or 0..1 ratio")).put("end_x", str("End X pixel, 0..1000 norm, or 0..1 ratio")).put("end_y", str("End Y pixel, 0..1000 norm, or 0..1 ratio")).put("duration_ms", str("Slide time in milliseconds, default 350")), listOf("start_x", "start_y", "end_x", "end_y")))
            .put(fn("hold_drag_xy", "Press and hold at a point, then slide to another point without lifting the finger", JSONObject().put("start_x", str("Start X pixel, 0..1000 norm, or 0..1 ratio")).put("start_y", str("Start Y pixel, 0..1000 norm, or 0..1 ratio")).put("end_x", str("End X pixel, 0..1000 norm, or 0..1 ratio")).put("end_y", str("End Y pixel, 0..1000 norm, or 0..1 ratio")).put("hold_ms", str("Hold time before dragging in milliseconds, default 600")).put("drag_ms", str("Drag time in milliseconds, default 500")), listOf("start_x", "start_y", "end_x", "end_y")))
            .put(fn("pinch_xy", "Two-finger pinch zoom and optional rotate at a screen point; use for Google Maps zoom", JSONObject().put("x", str("Center X pixel, 0..1000 norm, or 0..1 ratio")).put("y", str("Center Y pixel, 0..1000 norm, or 0..1 ratio")).put("scale", str("Above 1 zooms in, below 1 zooms out; default 1.5")).put("rotate_deg", str("Optional rotation in degrees, default 0")).put("duration_ms", str("Gesture time in milliseconds, default 450")), listOf("x", "y", "scale")))
            .put(fn("multi_touch_xy", "Run up to 5 simultaneous finger slides (multi-touch) for two-finger pan, rotate, or multi-finger gestures", JSONObject().put("fingers", str("JSON array of fingers: [{\\\"x1\\\":0.3,\\\"y1\\\":0.5,\\\"x2\\\":0.7,\\\"y2\\\":0.5,\\\"start_ms\\\":0,\\\"duration_ms\\\":400}]")).put("duration_ms", str("Default time per finger in milliseconds, default 400")), listOf("fingers")))
            .put(fn("system_action", "Run Android global action", JSONObject().put("action", str("home, back, recents, notifications, or quick_settings")), listOf("action")))
            .put(fn("drag_map_pin", "Pan the map to reposition the pin", JSONObject().put("dx", str("Horizontal pixels")).put("dy", str("Vertical pixels")), listOf("dx", "dy")))
            .put(fn("type_text", "Type text into the focused input field", JSONObject().put("text", str("Text")), listOf("text")))
            .put(fn("submit_search", "Press keyboard Enter or Search key", JSONObject().put("confirm", str("true")), listOf("confirm")))
            .put(fn("go_back", "Press Android Back button", JSONObject().put("confirm", str("true")), listOf("confirm")))
            .put(fn("swipe_up", "Swipe up to scroll or advance video", JSONObject().put("direction", str("up")), listOf("direction")))
            .put(fn("wait_and_read_screen", "Wait 1-5 seconds then read the screen", JSONObject().put("seconds", str("2")), listOf("seconds")))
            .put(fn("remember_fact", "Save a compact long-term memory: a person or relationship, a goal or constraint, a preference or style, or an open loop or decision to follow up later", JSONObject().put("fact", str("Short fact, for example 'Alex - coworker, tends to ask for last-minute shifts'")).put("category", str("people, goals, preferences, or open_loops")).put("keywords", str("Optional comma-separated tags")).put("subject", str("Optional person name for people memories")), listOf("fact")))
            .put(fn("save_custom_routine", "Save a reusable multi-step routine", JSONObject().put("trigger_phrase", str("Trigger")).put("steps", str("Steps")), listOf("trigger_phrase", "steps")))
                .put(fn("generate_video", "Generate a short video clip and show it inside the Maple chat UI", JSONObject().put("prompt", str("Detailed video description")), listOf("prompt")))
            .put(fn("edit_photo", "Edit the attached or last photo with an instruction and show it in the Maple chat UI", JSONObject().put("prompt", str("Edit instruction")), listOf("prompt")))
            .put(fn("cleanup_photo", "Clean up the attached photo: remove the background, upscale and enhance it, or make a passport-size ID photo. Shows the result in Maple chat", JSONObject().put("action", str("remove_background, upscale, or passport")).put("size", str("Passport photo size: 2x2, 1x1, 2x3, or 35x45. Default 2x2")).put("prompt", str("Optional extra instruction")), listOf("action")))
            .put(fn("edit_video", "Trim, cut, or mute a video clip on the phone and show the edited clip in Maple chat", JSONObject().put("path", str("Video file path, or 'last' for the newest generated clip")).put("start_sec", str("Start time in seconds")).put("end_sec", str("End time in seconds")).put("mute", str("true to remove sound, otherwise false")), listOf("start_sec", "end_sec")))
            .put(fn("generate_audio", "Make music, a sound effect, or a spoken voiceover and play it on the phone", JSONObject().put("type", str("music, sound, or voiceover")).put("prompt", str("Description of the music or sound, or the exact words to speak for voiceover")).put("voice", str("Optional voice name, default Kore")), listOf("type", "prompt")))
            .put(fn("translate_photo", "Read all text in the attached photo, detect its language, and translate it to the target language", JSONObject().put("language", str("Target language, for example English or Filipino")), listOf("language")))
            .put(fn("read_document", "Read the attached PDF, Word, Excel, or text document and summarize it or answer a question about it", JSONObject().put("question", str("Question about the document, or 'summarize'")).put("path", str("Optional file path or 'last' for the attached document")), listOf("question")))
            .put(fn("edit_document", "Edit the attached Word, Excel, or text document following an instruction and save the new file to Downloads/Maple", JSONObject().put("instruction", str("How to change the document")).put("path", str("Optional file path or 'last' for the attached document")), listOf("instruction")))
            .put(fn("create_document", "Create a new downloadable document file (PDF, Word, Excel, PowerPoint, or Notepad text) and save it to Downloads/Maple. If a document is attached with the Doc button, use it as the layout template", JSONObject().put("type", str("pdf, word, excel, powerpoint, or text")).put("content", str("What the document must contain, or the data to fill in")).put("title", str("Optional document title or file name")).put("template", str("Optional template file path, 'attached' to use the attached document, or 'none'")), listOf("type", "content")))
            .put(fn("assign_agent", "Optional. Switch to a specialist agent when the task needs one. You can call it in the same turn as the task tools.", JSONObject().put("agent", str("Agent name: Navigation, Shopping, Web Search, Creative, Media Control, Messaging, System, or Coordinator")).put("task", str("Short task summary")), listOf("agent", "task")))
            .put(fn("self_upgrade", "Upgrade Maple itself at runtime. Save, update, remove, or list Maple's own behavior rules, or change Maple's voice, avatar, or live HUD style. Use it when the user asks Maple to improve itself, learn a new rule, or change its own look or voice.", JSONObject().put("action", str("add, remove, list, or persona")).put("title", str("Short upgrade name, for add/remove")).put("instruction", str("Behavior rule Maple must follow, for add")).put("setting", str("voice, avatar, or hud, for persona")).put("value", str("New value, for persona")), listOf("action")))
            .put(fn("screen_observe", "Turn live screen observing on or off. When on, Maple sees fresh screenshots during the live session and speaks up only about important things on screen.", JSONObject().put("enabled", str("on or off")), listOf("enabled")))
            .put(fn("detect_ehs_finding", "Analyze a workplace safety or environmental observation (text and/or pending photo) under Philippine DOLE OSH and DENR-EMB rules. Returns structured findings with Safety/Environmental type, severity, law reference, hazard/impact, and corrective action, and shows them in the Maple findings pop-up.", JSONObject().put("observation", str("Finding text or inspection observation, or blank to inspect the pending photo")).put("use_photo", str("true to include the pending photo, otherwise false")), listOf()))
}
}
