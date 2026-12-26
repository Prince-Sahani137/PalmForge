package dev.aienv

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assert.assertThrows
import org.junit.Test

class MessagingTest {
    @Test fun messagesAreSplitUnderTheLimit() {
        assertEquals(listOf("hello"), splitMessage("  hello  ", 4000))
        assertTrue(splitMessage("   ", 4000).isEmpty())
        val long = (1..300).joinToString("\n") { "line $it " + "x".repeat(30) }
        val parts = splitMessage(long, 500)
        assertTrue(parts.size > 1)
        assertTrue(parts.all { it.length <= 500 })
        assertEquals(long.replace(Regex("\\s+"), " "), parts.joinToString(" ").replace(Regex("\\s+"), " "))
    }

    @Test fun pairCodeIsUnambiguousAndCommandsParse() {
        val code = generatePairCode()
        assertEquals(8, code.length)
        assertTrue(code.all { it in "ABCDEFGHJKLMNPQRSTUVWXYZ23456789" })
        assertEquals("/help" to "", messagingCommand("/start"))
        assertEquals("/pair" to "ABCD1234", messagingCommand("/pair ABCD1234"))
        assertEquals("/pair" to "ABCD", messagingCommand("/pair@PalmForgeBot ABCD"))
        assertEquals("/status" to "", messagingCommand("/STATUS"))
        assertEquals("/foo" to "bar", messagingCommand("/foo bar"))
        assertEquals("/models" to "", messagingCommand("/models"))
        assertEquals("/models" to "free", messagingCommand("/models@PalmForgeBot free"))
        assertEquals("/model" to "free", messagingCommand("/model@PalmForgeBot free"))
        assertEquals("/keys" to "", messagingCommand("/apikeys"))
        assertEquals("/connect" to "google AIza-x", messagingCommand("/setkey google AIza-x"))
        assertEquals("/disconnect" to "groq", messagingCommand("/delkey groq"))
        assertEquals("/provider" to "2", messagingCommand("/providers 2"))
        assertEquals("/connect" to "google AIza-x", messagingCommand("/connect google AIza-x"))
        assertNull(messagingCommand("hello /pair"))
        assertNull(messagingCommand("/etc/hosts"))
        val help = helpReply("telegram")
        for (c in listOf("/models", "/model", "/provider", "/keys", "/connect", "/disconnect", "/new", "/remember", "/memory", "/forget", "/status", "/phone")) {
            assertTrue("help missing $c", help.contains(c))
        }
        assertTrue(TELEGRAM_COMMANDS.isNotEmpty())
        assertTrue(TELEGRAM_COMMANDS.all { it.first.matches(Regex("[a-z0-9_]+")) && it.second.isNotBlank() })
        assertTrue(listOf("models", "model", "keys", "connect").all { c -> TELEGRAM_COMMANDS.any { it.first == c } })
        assertTrue(pairingReply(true, false).contains("Paired"))
        assertFalse(pairingReply(false, false).contains("Paired"))
        assertTrue(pairingReply(false, true).contains("already paired"))
    }

    @Test fun modelAndProviderPicksWork() {
        val models = listOf("google/gemma-4-26b-a4b-it:free", "deepseek/deepseek-chat", "z-ai/glm-4.7-flash")
        assertEquals(PickResult.Ok("deepseek/deepseek-chat"), pickModel("2", models))
        assertEquals(PickResult.Ok("z-ai/glm-4.7-flash"), pickModel("Z-AI/GLM-4.7-FLASH", models))
        assertEquals(PickResult.Ok("z-ai/glm-4.7-flash"), pickModel("glm-4.7", models))
        assertTrue(pickModel("9", models) is PickResult.None)
        assertTrue(pickModel("", models) is PickResult.None)
        assertTrue(pickModel("nope", models) is PickResult.None)
        val ambiguous = pickModel("deepseek", listOf("deepseek/chat", "deepseek/reasoner", "other"))
        assertTrue(ambiguous is PickResult.Ambiguous)
        assertEquals(2, (ambiguous as PickResult.Ambiguous).options.size)

        val connected = listOf(providerFor("google"), providerFor("groq"), providerFor("openai"))
        assertEquals("groq", pickProvider("2", connected)?.id)
        assertEquals("openai", pickProvider("OpenAI", connected)?.id)
        assertEquals("groq", pickProvider("gr", connected)?.id)
        assertEquals("openai", pickProvider("open", connected)?.id)
        assertNull(pickProvider("open", connected + providerFor("openrouter"))) // ambiguous between openai and openrouter
        assertEquals(null, pickProvider("5", connected))
        assertEquals(2, matchProviders("open", CATALOG).count { it.id == "openrouter" || it.id == "openai" })
        assertTrue(matchProviders("open", CATALOG).size >= 2)
        assertEquals("google", matchProviders("Google AI Studio", CATALOG).single().id)
    }

    @Test fun listsShowCurrentAndLimitLongModelLists() {
        val connected = listOf(providerFor("google"), providerFor("groq"))
        val list = providerListReply(connected, "groq")
        assertTrue(list.contains("1. Google AI Studio (google)"))
        assertTrue(list.contains("2. Groq (groq) — current"))
        assertTrue(providerListReply(emptyList(), "").contains("No providers"))

        val models = (1..50).map { "model-$it" }
        val shown = modelListReply(providerFor("google"), models, "model-3")
        assertTrue(shown.contains("(50, first 40)"))
        assertTrue(shown.contains("3. model-3 — current"))
        assertFalse(shown.contains("41. model-41"))
        assertTrue(shown.contains("other 10"))
        assertTrue(modelListReply(providerFor("google"), emptyList(), "").contains("/model <model-id>"))
        assertEquals("1. only — current", modelListReply(providerFor("google"), listOf("only"), "only").lines().last())
    }

    @Test fun telegramUpdatesSkipBotsAndReadCaptions() {
        val body = """{"ok":true,"result":[
          {"update_id":10,"message":{"message_id":1,"from":{"id":7,"first_name":"Prince","is_bot":false},"chat":{"id":7},"text":"/pair ABC"}},
          {"update_id":11,"message":{"message_id":2,"from":{"id":8,"first_name":"Bot","is_bot":true},"chat":{"id":8},"text":"hi"}},
          {"update_id":12,"message":{"message_id":3,"from":{"id":9,"first_name":"Ann"},"chat":{"id":9},"caption":"look"}},
          {"update_id":13,"edited_message":{"message_id":4,"from":{"id":7},"chat":{"id":7},"text":"old"}}
        ]}"""
        val list = parseTelegramUpdates(body)
        assertEquals(2, list.size)
        assertEquals(IncomingMessage(TG, "7", "7", "/pair ABC", updateId = 10, messageId = "1", senderName = "Prince"), list[0])
        assertEquals("Ann", list[1].senderName)
        assertEquals("look", list[1].text)
        assertTrue(parseTelegramUpdates("""{"ok":false,"description":"Unauthorized"}""").isEmpty())
        assertTrue(parseTelegramUpdates("not json").isEmpty())
    }

    @Test fun whatsAppWebhookAndRelayAreParsed() {
        val webhook = """{"object":"whatsapp_business_account","entry":[{"changes":[{"field":"messages","value":{
          "messaging_product":"whatsapp","metadata":{"phone_number_id":"123"},
          "contacts":[{"profile":{"name":"Prince"},"wa_id":"15551234"}],
          "messages":[{"from":"15551234","id":"wamid.1","timestamp":"1","type":"text","text":{"body":"hello"}},
                      {"from":"15559999","id":"wamid.2","timestamp":"2","type":"image","image":{"id":"x"}}]
        }}]}]}"""
        val parsed = parseWhatsAppWebhook(webhook)
        assertEquals(2, parsed.size)
        assertEquals(WA, parsed[0].channel)
        assertEquals("15551234", parsed[0].chatId)
        assertEquals("hello", parsed[0].text)
        assertEquals("Prince", parsed[0].senderName)
        assertEquals("", parsed[1].text)
        val inbox = parseRelayInbox("""{"messages":[{"seq":5,"id":"w2","from":"1555","name":"Ann","text":"/pair X"}],"cursor":5}""")
        assertEquals(1, inbox.size)
        assertEquals(5L, inbox[0].seq)
        assertEquals("Ann", inbox[0].senderName)
        assertTrue(parseRelayInbox("[]").isEmpty())
    }

    @Test fun freeModelsOnlyShowConfirmedFreeOnes() {
        val or = listOf("deepseek/deepseek-chat", "google/gemma-4-26b-a4b-it:free", "meta/llama:free", "paid/model")
        assertEquals(listOf("google/gemma-4-26b-a4b-it:free", "meta/llama:free"), freeModels("openrouter", or))
        assertEquals(listOf("glm-4.7-flash"), freeModels("zai", listOf("glm-4.7-flash", "glm-4.6")))
        assertTrue(freeModels("groq", listOf("llama-3.3-70b")).isEmpty())
        val reply = freeModelListReply(providerFor("openrouter"), freeModels("openrouter", or), "meta/llama:free")
        assertTrue(reply.contains("Free models for OpenRouter (2)"))
        assertTrue(reply.contains("2. meta/llama:free — current"))
        assertFalse(reply.contains("deepseek/deepseek-chat"))
        assertTrue(freeModelListReply(providerFor("groq"), emptyList(), "").contains("no models marked Free"))
    }

    @Test fun openCodeAndGatewayTitlesFormat() {
        val models = listOf("openai/gpt-5" to "GPT-5", "google/gemini" to "Gemini")
        val list = openCodeListReply(models, "google/gemini")
        assertTrue(list.contains("1. openai/gpt-5 — GPT-5"))
        assertTrue(list.contains("2. google/gemini — Gemini — current") || list.contains("2. google/gemini — current"))
        assertTrue(openCodeListReply(emptyList(), "").contains("no chat models"))
        val many = (1..70).map { "p/m$it" to "M$it" }
        assertTrue(openCodeListReply(many, "").contains("(70, first 60)"))

        assertEquals("Trip planning - telegram", gatewayChatTitle("Trip planning", "telegram"))
        assertEquals("hello world - whatsapp", gatewayChatTitle("  hello\n\nworld  ", "whatsapp"))
        assertEquals("Trip - telegram", gatewayChatTitle("Trip - telegram", "telegram"))
        assertEquals("New chat - telegram", gatewayChatTitle("   ", "telegram"))
        val long = gatewayChatTitle("x".repeat(80), "telegram")
        assertEquals(48 + 1 + " - telegram".length, long.length) // 48 chars + … + " - telegram"
        assertTrue(long.endsWith("… - telegram"))
    }

    @Test fun telegramCallbackQueriesAreParsed() {
        val body = """{"ok":true,"result":[
          {"update_id":20,"callback_query":{"id":"cb1","from":{"id":7,"first_name":"Prince","is_bot":false},
            "message":{"message_id":55,"chat":{"id":7}},"data":"mm:tier:f"}},
          {"update_id":21,"callback_query":{"id":"cb2","from":{"id":8,"is_bot":true},
            "message":{"message_id":56,"chat":{"id":8}},"data":"mm:home"}},
          {"update_id":22,"callback_query":{"id":"cb3","from":{"id":9},"message":{"message_id":57,"chat":{"id":9}}}}
        ]}"""
        val list = parseTelegramUpdates(body)
        assertEquals(1, list.size)
        val u = list.single()
        assertEquals(TG, u.channel)
        assertEquals("7", u.chatId)
        assertEquals("55", u.messageId)
        assertEquals("cb1", u.callbackId)
        assertEquals("mm:tier:f", u.callbackData)
        assertEquals("", u.text)
    }

    @Test fun modelMenusSplitFreeAndPaid() {
        val connected = listOf(
            providerFor("openrouter") to listOf("deepseek/deepseek-chat", "google/gemma-4-26b:free", "meta/llama:free"),
            providerFor("openai") to listOf("gpt-5", "gpt-5-mini"),
            providerFor("zai") to listOf("glm-4.7-flash", "glm-4.6"),
            providerFor("groq") to listOf("llama-3.3-70b"),
        )
        val free = tierEntries(connected, true)
        assertEquals(listOf("openrouter", "zai"), free.map { it.provider.id })
        assertEquals(listOf("google/gemma-4-26b:free", "meta/llama:free"), free[0].models)
        assertEquals(listOf("glm-4.7-flash"), free[1].models)
        val paid = tierEntries(connected, false)
        assertEquals(4, paid.size)
        assertTrue(paid[0].models.contains("deepseek/deepseek-chat"))

        val home = modelHomeReply()
        assertEquals(listOf("Free", "Paid"), home.buttons.single().map { it.text })
        assertEquals(listOf(ModelMenus.FREE, ModelMenus.PAID), home.buttons.single().map { it.data })

        val tier = modelTierReply(true, free, openCodeRunning = false, currentProvider = "openrouter", currentModel = "meta/llama:free")
        val buttons = tier.buttons.flatten()
        assertTrue(buttons.any { it.text.startsWith("OpenCode") && it.data == "mm:o:f" })
        assertTrue(buttons.any { it.text == "OpenRouter (2) · current" && it.data == "mm:p:f:openrouter" })
        assertFalse(buttons.any { it.text.startsWith("OpenAI") })
        assertTrue(tier.text.contains("Only confirmed free models"))
        assertTrue(tier.text.contains("OpenCode is not running") || tier.text.contains("it must be running"))

        val emptyTier = modelTierReply(false, emptyList(), openCodeRunning = false, currentProvider = "", currentModel = "")
        assertTrue(emptyTier.text.contains("No providers are connected yet"))
        assertTrue(emptyTier.buttons.flatten().any { it.data == "mm:o:p" })
    }

    @Test fun modelMenuPagesAndButtonsFitTelegramLimits() {
        val many = (1..30).map { "provider/model-with-a-long-name-$it" }
        val first = providerModelsReply(true, providerFor("openrouter"), many, "", "", 0)
        assertEquals(MENU_PAGE, first.buttons.filter { it.size == 1 && it[0].data.startsWith("mm:s:") }.size)
        assertTrue(first.text.contains("Page 1 of 3"))
        assertTrue(first.buttons.flatten().any { it.text == "Next ›" && it.data == "mm:p:f:openrouter:1" })
        assertFalse(first.buttons.flatten().any { it.text == "‹ Prev" })
        val selected = first.buttons.flatten().first { it.data.startsWith("mm:s:") }
        assertEquals("mm:s:f:openrouter:0", selected.data)

        val second = providerModelsReply(true, providerFor("openrouter"), many, "openrouter", many[15], 1)
        assertTrue(second.buttons.flatten().any { it.data == "mm:s:f:openrouter:12" })
        assertTrue(second.buttons.flatten().any { it.text == "✓ ${many[15]}" && it.data == "mm:s:f:openrouter:15" })
        assertTrue(second.buttons.flatten().any { it.text == "‹ Prev" && it.data == "mm:p:f:openrouter" })
        val last = providerModelsReply(true, providerFor("openrouter"), many, "", "", 99)
        assertTrue(last.text.contains("Page 3 of 3"))
        assertFalse(last.buttons.flatten().any { it.text == "Next ›" })
        assertTrue(providerModelsReply(true, providerFor("groq"), emptyList(), "", "").text.contains("no model list saved") ||
            providerModelsReply(true, providerFor("groq"), emptyList(), "", "").text.contains("no models marked Free"))
    }

    @Test fun openCodeMenuOnlyShowsFreeModelsInFreeTier() {
        val models = listOf(
            "openrouter/google/gemma-4-26b:free" to "Gemma",
            "openrouter/deepseek/deepseek-chat" to "DeepSeek",
            "zhipuai/glm-4.7-flash" to "GLM Flash",
            "openai/gpt-5" to "GPT-5",
        )
        assertEquals(listOf("openrouter/google/gemma-4-26b:free", "zhipuai/glm-4.7-flash"),
            openCodeTierModels(models, true).map { it.first })
        assertEquals(4, openCodeTierModels(models, false).size)
        val freeMenu = openCodeMenuReply(true, models, "zhipuai/glm-4.7-flash")
        assertTrue(freeMenu.text.contains("OpenCode · free models (2)"))
        assertTrue(freeMenu.buttons.flatten().any { it.text.startsWith("✓ zhipuai/glm-4.7-flash") && it.data == "mm:so:f:1" })
        assertFalse(freeMenu.buttons.flatten().any { it.text.contains("GPT-5") })
        val paidMenu = openCodeMenuReply(false, models, "")
        assertTrue(paidMenu.text.contains("all models (4)"))
        assertTrue(paidMenu.buttons.flatten().any { it.data == "mm:so:p:3" })
        assertTrue(openCodeMenuReply(true, listOf("openai/gpt-5" to "GPT"), "").text.contains("no confirmed free models"))
    }

    @Test fun keyMenuListsProvidersWithoutShowingKeys() {
        val connected = listOf(providerFor("openrouter"), providerFor("groq"))
        val reply = keysReply(connected)
        assertTrue(reply.text.contains("Connected: OpenRouter (openrouter), Groq (groq)"))
        assertTrue(reply.text.contains("/connect <provider> <api-key>"))
        val buttons = reply.buttons.flatten()
        assertEquals(listOf("kk:rm:openrouter", "kk:rm:groq"), buttons.map { it.data })
        assertTrue(buttons.all { it.text.startsWith("Remove ") })
        assertTrue(keysReply(emptyList()).text.contains("No providers are connected yet"))
        val confirm = keyRemoveConfirmReply(providerFor("groq"))
        assertEquals(listOf("kk:rm!:groq", KeyMenus.LIST), confirm.buttons.single().map { it.data })
        assertTrue(confirm.text.contains("Remove Groq's API key"))

        // Every callback the menus can emit fits Telegram's 64-byte callback_data limit.
        val all = listOf(ModelMenus.HOME, ModelMenus.FREE, ModelMenus.PAID, KeyMenus.LIST,
            ModelMenus.provider("f", "huggingface", 99), ModelMenus.select("p", "huggingface", 999),
            ModelMenus.openCode("f", 99), ModelMenus.openCodeSelect("p", 999),
            KeyMenus.remove("huggingface"), KeyMenus.removeConfirm("huggingface"))
        assertTrue(all.all { it.toByteArray().size <= 64 })
    }

    @Test fun botTokensAreRedactedFromErrors() {
        val out = redact("POST https://api.telegram.org/bot123456:ABCdef_ghi-jkl/method failed")
        assertFalse(out.contains("ABCdef"))
        assertTrue(out.contains("[redacted]") || out.contains("[secret]"))
    }

    @Test fun messagingRequiresPrivateSenderIdentity() {
        val privateMsg = IncomingMessage(TG, "7", "7", "/status", chatType = "private")
        val groupFromPaired = IncomingMessage(TG, "-100123", "7", "/status", chatType = "supergroup")
        val groupFromOther = IncomingMessage(TG, "-100123", "8", "/status", chatType = "group")
        val waPrivate = IncomingMessage(WA, "15551234", "15551234", "hi")
        assertTrue(MessagingAccess.isPrivateChat(privateMsg))
        assertTrue(MessagingAccess.isAuthorized(privateMsg, setOf("7")))
        assertFalse(MessagingAccess.isAuthorized(privateMsg, setOf("8")))
        // A group chat ID is never an identity; even a paired sender cannot run commands in a group.
        assertFalse(MessagingAccess.isPrivateChat(groupFromPaired))
        assertFalse(MessagingAccess.isAuthorized(groupFromPaired, setOf("7", "-100123")))
        assertFalse(MessagingAccess.canRunCommand(groupFromPaired, setOf("7"), "/connect"))
        assertFalse(MessagingAccess.isAuthorized(groupFromOther, setOf("-100123")))
        assertTrue(MessagingAccess.canPair(privateMsg))
        assertFalse(MessagingAccess.canPair(groupFromPaired))
        assertTrue(MessagingAccess.isAuthorized(waPrivate, setOf("15551234")))
        assertFalse(MessagingAccess.isPrivateChat(waPrivate.copy(chatId = "other", senderId = "15551234")))
        // Sensitive commands are explicitly private-chat only.
        for (c in listOf("/connect", "/disconnect", "/remember", "/memory", "/forget", "/phone")) {
            assertTrue(c in MessagingAccess.SENSITIVE_COMMANDS)
            assertFalse(MessagingAccess.canRunCommand(groupFromPaired, setOf("7"), c))
            assertTrue(MessagingAccess.canRunCommand(privateMsg, setOf("7"), c))
        }
    }

    @Test fun telegramParserCapturesChatTypeAndRequiresSender() {
        val body = """{"ok":true,"result":[
          {"update_id":1,"message":{"message_id":1,"from":{"id":7,"is_bot":false},"chat":{"id":7,"type":"private"},"text":"hi"}},
          {"update_id":2,"message":{"message_id":2,"from":{"id":7,"is_bot":false},"chat":{"id":-1001,"type":"supergroup"},"text":"hi"}},
          {"update_id":3,"message":{"message_id":3,"chat":{"id":7,"type":"private"},"text":"no from"}}
        ]}"""
        val list = parseTelegramUpdates(body)
        assertEquals(2, list.size)
        assertEquals("private", list[0].chatType)
        assertTrue(MessagingAccess.isPrivateChat(list[0]))
        assertEquals("supergroup", list[1].chatType)
        assertFalse(MessagingAccess.isPrivateChat(list[1]))
        assertFalse(MessagingAccess.isAuthorized(list[1], setOf("7", "-1001")))
        val cb = """{"ok":true,"result":[{"update_id":4,"callback_query":{"id":"c","from":{"id":7},"message":{"message_id":2,"chat":{"id":-1001,"type":"group"}},"data":"mm:home"}}]}"""
        val parsed = parseTelegramUpdates(cb).single()
        assertFalse(MessagingAccess.isPrivateChat(parsed))
    }

    @Test fun pairingAttemptsAreRateLimitedAndCooldown() {
        var now = 1_000_000L
        val limiter = PairingRateLimiter(clock = { now }, maxPerPeer = 3, maxGlobal = 5, windowMs = 10_000, cooldownMs = 2_000)
        repeat(3) {
            assertTrue(limiter.allow(TG, "7"))
            limiter.recordFailure(TG, "7")
        }
        assertFalse(limiter.allow(TG, "7"))
        now += 2_001 // cooldown passed but failures are still inside the window
        assertFalse(limiter.allow(TG, "7"))
        now += 8_000 // window cleared
        assertTrue(limiter.allow(TG, "7"))
        limiter.recordSuccess(TG, "7")
        assertTrue(limiter.allow(TG, "7"))
        // Global limiter also stops flooding from many new sender IDs.
        repeat(5) { i -> assertTrue(limiter.allow(WA, "1000$i")); limiter.recordFailure(WA, "1000$i") }
        assertFalse(limiter.allow(WA, "99999"))
    }

    @Test fun pairingCodesExpireAndRejectReuseOrWrongInput() {
        assertTrue(pairCodeMatches("ABCD1234", 2_000, false, "abcd1234", 1_999))
        assertTrue(pairCodeMatches("ABCD1234", 2_000, false, " ABCD1234 ", 1_000))
        assertFalse(pairCodeMatches("ABCD1234", 2_000, false, "abcd1234", 2_000))
        assertFalse(pairCodeMatches("ABCD1234", 2_000, true, "abcd1234", 1_000))
        assertFalse(pairCodeMatches("ABCD1234", 2_000, false, "WRONG123", 1_000))
        assertFalse(pairCodeMatches(null, 2_000, false, "abcd1234", 1_000))
        assertFalse(pairCodeMatches("ABCD1234", 2_000, false, "", 1_000))
    }

    @Test fun relayInboxUsesHeaderNotQuerySecret() {
        val url = relayInboxUrl("https://relay.example/palm", 42, 15).toString()
        assertEquals("https://relay.example/palm/inbox?after=42&wait=15", url)
        assertFalse(url.contains("secret"))
        assertThrows(IllegalArgumentException::class.java) { relayInboxUrl("http://relay.example", 0, 0) }
        assertThrows(IllegalArgumentException::class.java) { relayInboxUrl("https://user:pass@relay.example", 0, 0) }
        assertThrows(IllegalArgumentException::class.java) { relayInboxUrl("https://relay.example?secret=x", 0, 0) }
        assertThrows(IllegalArgumentException::class.java) { WhatsAppRelay("http://relay.example", "s3cret") }
        assertThrows(IllegalArgumentException::class.java) { WhatsAppRelay("https://relay.example", " ") }
        WhatsAppRelay("https://relay.example", "s3cret") // construction validates URL/secret without network
    }
}
