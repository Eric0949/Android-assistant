         put(
             tool(
                 "set_alarm",
                 "Set an alarm on the device clock.",
                 JSONObject()
                     .put("hour", intProp("Hour in 24-hour format (0-23)"))
                     .put("minute", intProp("Minute (0-59)"))
                     .put("label", strProp("Alarm label")),
                 listOf("hour", "minute")
             )
         )
         put(
             tool(
                 "click_by_text",
                 "Tap a button or element on the active screen matching visible text.",
                 JSONObject().put("text", strProp("Visible label or text to tap")),
                 listOf("text")
             )
         )
         put(
             tool(
                 "type_text",
                 "Type text into the currently focused input box on screen.",
                 JSONObject().put("text", strProp("Text to type")),
                 listOf("text")
             )
         )
         put(
             tool(
                 "swipe_up",
                 "Scroll down / swipe up on the active screen (such as next TikTok video).",
                 JSONObject().put("direction", strProp("Direction to swipe, default up")),
                 listOf("direction")
             )
         )
         put(
             tool(
                 "wait_and_read_screen",
                 "Wait a few seconds for an app to finish loading and inspect the screen elements.",
                 JSONObject().put("seconds", intProp("Seconds to wait (1 to 5)")),
                 listOf("seconds")
             )
         )
         put(
             tool(
                 "set_wake_word",
                 "Change the assistant's voice activation wake word.",
                 JSONObject().put("wake_word", strProp("New activation wake word or phrase")),
                 listOf("wake_word")
             )
         )
     }
 }
