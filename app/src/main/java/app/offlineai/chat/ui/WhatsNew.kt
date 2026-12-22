package app.offlineai.chat.ui

import android.app.Activity

/**
 * What changed, shown once after an update brings a new list (never on a first install, where
 * none of it is new). Raise [VERSION] whenever [ITEMS] changes.
 */
object WhatsNew {
    const val VERSION = 30

    private val ITEMS = listOf(
        "A home screen widget" to "Hold an empty spot on the home screen, Widgets, Nyx: Ask Nyx opens a new chat, the " +
            "microphone a chat to talk in, and the picture button Pictures. It goes away while Nyx is hidden as a game.",
        "Take a photo" to "In a chat, + then Camera takes a photo with the phone's camera and adds it to your message.",
        "Shorter model cards" to "On the Models screen each model's description is three lines; tap it to read the rest.",
        "Share to Nyx" to "In any app, Share and pick Nyx: text, a link, photos, videos, sound or any file open in a " +
            "new chat, ready for your question. Nothing is sent until you send it.",
        "Ask Nyx about picked words" to "Pick some words in another app and choose Ask Nyx in the menu over them " +
            "(under ⋮ on some phones): they open in a new chat.",
        "Cleaner settings" to "Each setting shows what it is set to on the right, with a line of help under it. Tap " +
            "one to see all of its help and choose from a sheet.",
        "A new start screen" to "A new chat greets you for the time of day, with four ideas to try as cards (a new few " +
            "for each chat) and round buttons for Talk, Character, Picture and Tools.",
        "Models from a Hugging Face page" to "Models, Download from Hugging Face or a link: paste a model's page " +
            "(huggingface.co/owner/model) and pick one of its files. The one that fits this phone best is ticked, and its " +
            "picture support comes with it. Links to .litertlm files work too.",
        "Reads more files" to "PDFs with words in them are read as text on Android 15 and up: every page, and models " +
            "that see no pictures read them too (scans still go as pictures of their pages). Also .tar, .tar.gz and .gz " +
            "archives, RTF documents, Jupyter notebooks, text saved as UTF-16 or in older encodings, and more kinds of code.",
        "Help with the words" to "Pictures, the ✦ button next to Make: Make my words better has your chat model turn a " +
            "few words into a full description (light, place, style), and ✦ again puts yours back. Surprise me gives an " +
            "idea to start from, and Used before lists the words of your last pictures.",
        "Full screen pictures" to "Tap a picture to see it full screen: pinch or double-tap to zoom in, swipe for the " +
            "next one, drag down to close. Share, Save and More are at the bottom.",
        "Make a picture of a reply" to "Hold a reply, Make a picture of this: Pictures opens with its words.",
        "Pin chats" to "Chats, ⋮ on a chat, Pin to the top: pinned chats stay above the rest.",
        "Your own picture and video models" to "Pictures, the model chip, Add your own model: paste a link (Hugging Face or " +
            "Civitai) or pick a .safetensors or .gguf file. Stable Diffusion 1.5, SDXL, Pony, Illustrious, FLUX.2 klein 4B " +
            "and Z-Image fine-tunes, and Wan2.1 1.3B video. Nyx reads what kind it is, picks its settings and downloads the " +
            "helper files it needs; big ones are made smaller as they load so they fit in memory.",
        "LoRAs" to "Add LoRAs the same way and switch them on or off, each with its own strength. Each one is only used " +
            "with the kind of model it was made for.",
        "Start from a photo" to "The Photo chip: pick a photo and describe the new picture. With FLUX.2 klein, say what to " +
            "change (\"make it night\", \"add a hat\").",
        "More at once" to "The More chip: up to four pictures at a time, guidance, and words to keep out.",
        "Faster pictures" to "More, Skip similar steps (on by default): steps that would change little are skipped, " +
            "so pictures with 10 or more steps come out sooner. Turn it off for the sharpest detail.",
        "Make it 4 times bigger" to "Open a picture, Make it 4 times bigger: Real-ESRGAN, a 67 MB download the first time. " +
            "Pictures up to 768 px; it takes minutes, and shows how far it has got.",
        "Start a new one from this" to "Open a picture and use it as the photo for the next one.",
        "Smoother scrolling" to "Pictures in the grid are now loaded in the background.",
        "Choose the engine" to "Settings, Inference engine: llama.cpp, bitnet.cpp (Microsoft's engine for 1.58-bit " +
            "models: BitNet 2B, Falcon-E 1B and 3B), LiteRT-LM (Google's phone engine: Gemma 4, Qwen3.5, LFM) or MNN " +
            "(Alibaba's: Qwen3, Qwen2.5 Coder, LFM2.5, MiniCPM5). LiteRT-LM and MNN can use the graphics chip. Picking " +
            "one shows only its models; Automatic shows them all.",
        "A quieter look" to "The glowing ball is now a flat moon, the sparkle icons are real icons, labels are no longer in capitals, buttons are less round, " +
            "spacing is even, grey text is easier to read, and taps settle without bouncing.",
        "Changes, not rewrites" to "Ask for a change to code in the chat (\"fix the crash\", \"add a score\") and the model " +
            "writes only the changed lines; Nyx puts them into the code and shows it whole. Seconds instead of minutes " +
            "for a long file. Settings, Replies, to turn it off.",
        "Three more coders" to "Qwen2.5 Coder 1.5B (1 GB, fast, 71% of HumanEval), Qwen2.5 Coder 7B and Yi-Coder 9B.",
        "Stays loaded longer" to "Settings, Keep the model loaded while away: 2, 10 or 30 minutes, or always, so coming " +
            "back from another app does not mean waiting for it to load.",
        "Lighter" to "Picture previews take half the memory and are let go when Android needs it back.",
        "Attach any file" to "Paperclip, File: APKs (name, package, version, permissions, what it is built with), ZIPs " +
            "(what is inside and its text files), PDFs (as pictures of their pages), Word, Excel, PowerPoint, code, text, " +
            "anything (its readable strings). Read here on the phone; the model or Gemini gets what was read.",
        "Pictures for Gemini" to "With Gemini writing every reply, photos and videos can be attached even when the model on " +
            "the phone cannot see pictures.",
        "Faster Gemini" to "A model found busy is asked last for ten minutes (it took ten seconds to say so), quick " +
            "messages think lightly unless Think is on, and the speed under a reply is no longer nonsense.",
        "Quicker repeat searches" to "The same search within ten minutes (asked again, written again) answers at once.",
        "No more stuck \"Starting…\"" to "While Gemini answers you see what it is doing (asking, searching with Google, " +
            "trying again while Google is busy), a connection that stalls gives up after a minute instead of three, " +
            "and a reply that shows nothing for 20 seconds says so and how to stop it.",
        "New game icon" to "Ping Pong Pro has two crossed bats and a ball on its table.",
        "Updated" to "Newest llama.cpp (b12855) with all of this app's speed-ups carried over; Android libraries updated; " +
            "a smoother chat while long replies are written.",
        "Kestrel 4B Coder" to "The best fast coder for this phone: writes working code nearly as often as a 9B model at " +
            "the speed of a 4B one, and drafts ahead to write faster still. In the list of models.",
        "Gemini keeps going" to "When Google's servers are busy (503) or a model's free uses are spent, Nyx tries again, " +
            "then another free Gemini model, then lets the model on this phone answer instead of giving up. With Search " +
            "on, Gemini now searches with Google itself: fresher, better results, listed under your message.",
        "Bigger coding models" to "Qwen3 Coder 25B-A3B runs on one 8 GB phone: 25B of coding knowledge, only 3B at work on " +
            "each word, so it writes quickly (squeezed hard to fit, so check its code). Qwopus3.8 27B Coder, the " +
            "strongest coder here, runs across two phones (Phones together).",
        "Smarter search" to "Questions about Nyx itself (\"when were you created?\") and small talk are no longer searched, " +
            "even on Always: they found Bible verses. Nyx is told which app and model it is when you ask.",
        "Gemini, free" to "When the model on this phone is not enough, Google's Gemini can write the reply, free: get a " +
            "key at aistudio.google.com and paste it in Settings, Gemini. Then tap ⋯ under a reply, Ask Gemini (kept " +
            "next to the phone's version: flip with ‹ ›), or let Gemini write every reply. Claude is gone (it was paid).",
        "Smoother message box" to "Solid now: the reply's words no longer flicker through it while they are written, " +
            "and the phone draws less while a reply streams.",
        "TikTok, Instagram, Reddit…" to "Ask for a video or post on TikTok, Instagram, Reddit, X, Twitch and more and the " +
            "search looks on that site and lists links. Misspelt names (\"tiltok\") are understood, and \"on TikTok " +
            "instead\" after a YouTube request searches TikTok only.",
        "Videos and links" to "Asking for a video (\"a teardown video of my phone\") searches YouTube itself and lists " +
            "the videos with their channel, length and link, in a second or two. Asking for links or websites lists " +
            "them as links.",
        "Your phone by name" to "\"My phone\" or \"the phone\" in a search becomes this phone's name, so the results are " +
            "about it. Gadgets taken apart are found as teardowns.",
        "Message box fix" to "With the keyboard up on an empty chat, the suggestions no longer show through the message box.",
        "Search helps, not hijacks" to "With Search on, asking it to make something (\"make a snake game\", \"write " +
            "a poem\") gets the thing made, using the websites only as reference, instead of a summary of them. " +
            "Questions get a plain answer first, no \"The direct answer is\" or headings.",
        "Web search reads up to 100 websites" to "Long-press Search (or Settings, Web search) to pick 2 to 100. " +
            "Google's results (through Startpage) join DuckDuckGo and Bing, all the websites are read at once, and " +
            "only the best passages go to the model, so more sites cost no more tokens.",
        "Answers, not links" to "Replies explain what was found in their own words, with [1] citations, instead of " +
            "listing the results. Under your message: how many websites were read and which were used.",
        "Search fixes" to "Names keep their small words (\"world of gumball\"), so the engines find the right thing; " +
            "the list of sites under your message now shows as soon as the search ends.",
        "Finest picture detail" to "Settings, Picture detail, Finest: the model sees the whole picture and close-ups of " +
            "its parts, so small text and fine details are read. Tap a picture's close-ups with Next close-up.",
        "Searches when unsure" to "On Auto, a reply that says it is not sure or only knows up to its training is " +
            "searched on the web and written again. Replies only give links the search found.",
        "Fixes" to "The send button no longer slides off the edge with Search on; tapping Search or Think no longer " +
            "queues notes; links written as [text] (link) open; newest llama.cpp (b12800).",
        "Table tennis" to "The camera sits further back, so wide balls and your racket stay on the screen, the racket " +
            "stays under your finger, and the levels fit on one line.",
        "Auto web search" to "The Search button under the message box goes Off, Auto and Always. On Auto, questions " +
            "about facts, news, prices, dates or people are searched on the web first, and replies trust the results " +
            "over what the model remembers.",
        "Phone commands" to "Type \"open settings\", \"open wifi\", \"open YouTube\", \"flashlight on\", \"set an alarm " +
            "for 7:30 am\", \"set a timer for 5 minutes\", \"call 555 1234\" or \"text 555 1234 on my way\": done right away.",
        "New message box" to "What you type gets the full width; the paperclip, Search, Think and send sit underneath.",
        "Web search fixes" to "Misspelt names are corrected before searching (\"sparyground\" finds Sprayground), only " +
            "your latest message goes to the model with its results (older ones no longer cost tokens or confuse " +
            "replies), and when the pages say little, the search engines' own top results are used.",
        "Web search: more sites, quicker" to "It now asks DuckDuckGo and Bing at once, so answers come from many sites, " +
            "not just Wikipedia, and no longer waits for one that is slow (about 3 seconds instead of 8). Questions are " +
            "searched as keywords (\"come out\" becomes \"release date\"), and pages that only share a word with your " +
            "question are left out instead of filling the reply's memory.",
        "Ping Pong Pro" to "A new icon and name for the game, and your racket reaches wide balls: it moves further than " +
            "your finger, so the edge of the table is no longer off the screen.",
        "Better web search, fewer tokens" to "It reads up to six pages and keeps only the passages that answer you " +
            "(about 400 tokens instead of up to 1,000; Settings, Web search, How much it reads), and links and the " +
            "[1], [2] in a reply open the page.",
        "Thinking button" to "The light bulb in the message box turns thinking on or off for the next replies: on, " +
            "the model thinks first (better on hard questions); off, it answers straight away with fewer tokens.",
        "Web search" to "Nyx can now look things up: tap the paperclip, then Search the web. Each message you send " +
            "is searched (DuckDuckGo, or Brave Search or your own SearXNG server in Settings), the top pages are read " +
            "here on the phone, and the answer cites them, with the pages listed under your message. It is off " +
            "until you turn it on; the globe in the message box turns it off again, and then nothing leaves the phone.",
        "Pictures read up to 16 times faster" to "Reading a picture on Detailed took minutes; on our ARM test " +
            "machine Gemma 4 E2B now reads one in 6 seconds instead of 95, Qwen3.5 in 4 instead of 65, and " +
            "Ternary Bonsai 2 9B and LFM2.5-VL in 23 instead of about 185. The picture part now uses the " +
            "processor's fast matrix layout and its 8-bit dot-product instructions, like the chat models do. " +
            "Picture parts that come as 16-bit files also take half the memory.",
        "Faster on newer phones" to "On phones whose processor has SVE2, part of reading every long message " +
            "ran without the processor's vector instructions. It uses them now.",
        "Tidier screens" to "The send button sits evenly inside the message box, tables fill their card, every " +
            "row of the model menu lines up, Tools has its own icon, and the Pictures screen's buttons no " +
            "longer sit over text.",
        "No more crashes from a long context" to "A context size bigger than the phone's free memory can hold no " +
            "longer slows a model to a crawl or gets Nyx closed: each model gets as much of it as fits, measured " +
            "for that model when it loads, and the top of the chat says \"fit to memory\" when it was lowered.",
        "Faster long chats" to "Writing no longer slows down as much as a chat grows: the conversation memory " +
            "is read once for all the parts of the model that share it, instead of up to eight times, with half " +
            "the work per step on most phones. Long chats now write faster than before the engine update, and " +
            "bigger models using the smaller 8-bit memory (when the phone is short of it) are up to half again " +
            "as fast.",
        "Free memory while away" to "Two minutes after you leave Nyx (or while the game is open), the model " +
            "leaves memory so the phone stays quick and Android does not close Nyx for it. It loads again when " +
            "you come back. Settings, Free memory while away.",
        "Message box" to "Pressing Enter in an empty box no longer makes it tall and empty, and the chat fades out " +
            "behind the box instead of showing through under it.",
        "Lighter E4B models" to "Gemma 4 E4B and E2B now download Google's own 4-bit trained versions: 4.2 GB " +
            "instead of 5, 2.6 GB in memory instead of 3, and faster on the phone's processor, with the same " +
            "answers. Nemotron Bolt and the uncensored E4B got lighter files too. An older copy you already have " +
            "keeps working and shows under Your files with the lighter one to download.",
        "Memory, measured" to "The app now reads each model's file to see how much of it has to stay in memory, " +
            "instead of guessing from its size, and picks fast or low-memory mode from that.",
        "Tools" to "Translate (37 languages), Humanize, Summarize, Fix grammar, Rewrite, Shorten, More formal or " +
            "casual, Bullet points, Explain simply, Write a reply, Notes to email. From the chat's empty screen, " +
            "the model menu, or a message's long-press menu.",
        "Made for one job" to "Index-Translate 2B (150 languages, also text in photos) and Humanizer 12B; Tools uses " +
            "them when they are on the phone.",
        "New models" to "LFM3 1.7B and LFM3-VL 2B from Liquid AI, and Ternary Bonsai 2 27B (Qwen3.8 27B) for two phones.",
        "Better pictures" to "FLUX.2 klein 4B and Z-Image Turbo: they follow long prompts and can write words into " +
            "the picture.",
        "Ping Pong" to "Real table tennis now: a regulation table in perspective, a ball that flies and bounces, " +
            "rackets, the rules (first to 11, serve every two points) and the sounds.",
        "Faster engine" to "llama.cpp b12670 (now b12800), with the app's own ARM kernels moved onto it.",
        "Encrypted" to "Chats, Memory, characters and paired phones are now encrypted on the phone with a key kept in " +
            "its Keystore, and the app's code is scrambled so it is hard to read if the APK is taken apart.",
        "Reply versions" to "Write again keeps the earlier replies: flip between them with the arrows under the last " +
            "reply, and the chat goes on from the one you pick.",
        "Characters" to "Chat with someone: a storyteller, a study buddy, a debate partner, or anyone you make (name, " +
            "personality, how they open the chat). Hold the New chat button, or tap the model's name, then Characters.",
        "Continue" to "A reply cut off by its length limit, or stopped, has a Continue button: the model carries on " +
            "writing it from where it stopped, in the same message.",
        "Memory" to "Nyx can remember things about you across every chat: long-press a message and pick Remember " +
            "this, or add notes in Settings, Memory. They stay on the phone.",
        "Phones together" to "Run models bigger than one phone's memory across two phones on the same Wi-Fi (or one on " +
            "the other's hotspot). On the second phone: Settings, Phones together, Let another phone use this one. On " +
            "this one, pair it with the code it shows. A model that does not fit here then shares its memory. If the " +
            "other phone leaves, the reply stops with a message and the model loads again here.",
        "Nyx" to "A new name, icon and look: menus that rise from the bottom, a message box that floats over the " +
            "chat like frosted glass, and motion that follows your finger.",
        "Pictures" to "Make pictures from words, here on the phone: tap Make a picture in a new chat, or the paperclip. " +
            "Seven picture models, from SDXS (seconds) to DreamShaper XL Turbo (the best looking); styles, shapes, " +
            "and Steps from 1 to 30. Pictures carry on in the background, with a notification when one is ready.",
        "Steadier speed" to "Replies keep the phone's processor at full speed for the whole reply, and the " +
            "conversation memory is kept compact when memory is tight.",
        "Hide as a game" to "Settings, Privacy: the launcher shows a ping pong game instead; a secret code typed as " +
            "the player name opens Nyx.",
        "New models" to "Spark-X2.6 4B and 1.7B, Nemotron 3.5 Bolt E4B, Ornith 1.5 9B, and for pictures and video " +
            "Qwen3-VL 2B, 4B and 8B and LFM2.5-VL 3B.",
        "Answers sooner" to "Thinking models now answer after 1024 tokens of thinking (Settings, Thinking budget), " +
            "and a long chat no longer has to be read again from the start on every turn once it fills the context.",
        "Models screen" to "Search, what each model can do at a glance, whether it fits in memory before you " +
            "download it, and download speed with time left.",
        "In the chat" to "Read a reply aloud or share it, readable maths, things to try in a new chat, and switching " +
            "models by tapping the model's name at the top.",
        "Speak instead of typing" to "With the message box empty, the send button is a microphone: what you say is " +
            "written into the box by the phone's own offline speech recognition (Android 12 and later). Hold it, tap " +
            "Talk in a new chat, or long-press the app's icon and pick Talk, to talk: each reply is read aloud, then " +
            "it listens again.",
        "Settings" to "Ready-made styles for the system prompt, and an accent colour from your wallpaper.",
        "Work together" to "Have each message answered two or three times separately, then checked and settled in a " +
            "review: by the model itself, or with a second model on the phone loaded next to it. Tap the model's name " +
            "at the top, then Work together.",
        "About" to "What the app promises, credits for everyone it is built on, and their licenses (Settings, About).",
    )

    /** Shows the list if this is an update the person has not seen it for; remembers either way. */
    fun maybeShow(activity: Activity, seen: Int, remember: (Int) -> Unit) {
        if (seen >= VERSION) return
        remember(VERSION)
        val fresh = try {
            val info = activity.packageManager.getPackageInfo(activity.packageName, 0)
            info.firstInstallTime == info.lastUpdateTime
        } catch (e: Exception) {
            true
        }
        if (!fresh) show(activity)
    }

    /** The list, whenever asked for (About has a row for it). */
    fun show(activity: Activity) {
        val sheet = Sheet(activity, "What's new")
        for ((title, body) in ITEMS) sheet.view(activity.sheetParagraph(title, body))
        sheet.button("Got it") {}.show()
    }
}
