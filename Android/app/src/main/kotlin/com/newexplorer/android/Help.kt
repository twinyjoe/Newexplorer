package com.newexplorer.android

import android.app.Activity
import android.content.ClipData
import android.content.ClipboardManager
import android.os.Build

/** Short answers, and what someone needs to know about this phone to find a fault. */
object Help {
    private class Topic(val icon: Int, val title: String, val text: String)

    private val trash = Topic(
        R.drawable.ic_delete, "The trash",
        "What you delete on this phone goes to the trash. Put back returns it to the folder it was in. If something else has its name there now, both stay.\n\n" +
            "It waits until you empty the trash. The app never empties it by itself, and until then it keeps its space.\n\n" +
            "It lies in a hidden folder on the same drive. So what was on a memory card is only here while the card is in. A cleaning app may remove hidden folders, and if you uninstall NewExplorer, what you deleted from App files goes with it.\n\n" +
            "These are gone at once: what you delete on a PC or a server, what a PC deletes on this phone, and a file that you replace.",
    )

    private val topics = listOf(
        Topic(
            R.drawable.ic_copy, "Copy and move files",
            "Hold a file for its menu, or tap Select at the top and tick several. Copy or Cut them, open the other folder and tap Paste here.\n\n" +
                "Send copies what is ticked into the folder of the other pane. The other pane is behind the other tab, or next to this one after a tap on the panes at the top.",
        ),
        Topic(
            R.drawable.ic_pc, "Connect a PC",
            "Install NewExplorer Companion on the PC. Tap Add a PC or server here, then Scan the code of your PC. The code is in Companion, in Settings under Connections.\n\n" +
                "Press Approve on the PC when both show the same six digits. Phone and PC have to be in the same network, or on a USB cable after Switch to USB in Companion.",
        ),
        trash,
        Topic(
            R.drawable.ic_layers, "When it doesn’t run smoothly",
            "Open Settings and turn on Plain look without glass. If it is smooth then, the glass is too much for this phone. The app also changes to a simpler glass by itself when it notices that.\n\n" +
                "Copy details for a report, in the list before this, has what helps to find the reason.",
        ),
        Topic(
            R.drawable.ic_phone, "What the app sees",
            "With access to all files it reads the folders of this phone to show them. It sends files only where you copy, share or open them, and to a PC that you let open this phone.\n\n" +
                "It has no account, no advertising and no server of its own.",
        ),
    )

    fun show(screen: Activity) = choices(screen, "Help", topics.map { topic -> Choice(topic.icon, topic.title) { tell(screen, topic.title, topic.text) } } +
        null + Choice(R.drawable.ic_text, "Copy details for a report", "Version, phone, screen and glass. No names of files") { copy(screen) })

    fun trash(screen: Activity) = tell(screen, trash.title, trash.text)

    private fun copy(screen: Activity) {
        val text = details(screen)
        screen.getSystemService(ClipboardManager::class.java).setPrimaryClip(ClipData.newPlainText("NewExplorer", text))
        tell(screen, "Copied", "$text\n\nPaste it where you report the problem.")
    }

    fun details(screen: Activity): String {
        val size = screen.resources.displayMetrics
        @Suppress("DEPRECATION")
        val rate = Math.round(screen.windowManager.defaultDisplay.refreshRate)
        val settings = screen.app.settings
        val glass = when (Glass.level(screen)) {
            Glass.Level.LIVE -> "live"
            Glass.Level.STILL -> if (settings.slowGlass) "simple, because the live one was too slow" else "simple"
            Glass.Level.SOLID -> "off"
        }
        return "NewExplorer ${version(screen)}\nAndroid ${Build.VERSION.RELEASE}, ${Build.MANUFACTURER} ${Build.MODEL}\n" +
            "Screen ${size.widthPixels} × ${size.heightPixels}, $rate Hz, text ${Math.round(screen.resources.configuration.fontScale * 100)} %\n" +
            "Glass $glass, background ${settings.background.title}, ${if (settings.tabs) "tabs" else "two panes"}"
    }
}
