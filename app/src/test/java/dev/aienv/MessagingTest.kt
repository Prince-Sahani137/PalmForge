package dev.aienv

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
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
        assertEquals("/model" to "", messagingCommand("/models"))
        assertEquals("/model" to "free", messagingCommand("/model@PalmForgeBot free"))
        assertEquals("/provider" to "2", messagingCommand("/providers 2"))
        assertEquals("/connect" to "google AIza-x", messagingCommand("/connect google AIza-x"))
        assertNull(messagingCommand("hello /pair"))
        assertNull(messagingCommand("/etc/hosts"))
        val help = helpReply("telegram")
        for (c in listOf("/model", "/provider", "/connect", "/disconnect", "/new", "/remember", "/memory", "/forget", "/status", "/phone")) {
            assertTrue("help missing $c", help.contains(c))
        }
        assertTrue(TELEGRAM_COMMANDS.isNotEmpty())
        assertTrue(TELEGRAM_COMMANDS.all { it.first.matches(Regex("[a-z]+")) && it.second.isNotBlank() })
        assertTrue(TELEGRAM_COMMANDS.any { it.first == "model" } && TELEGRAM_COMMANDS.any { it.first == "connect" })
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

    @Test fun botTokensAreRedactedFromErrors() {
        val out = redact("POST https://api.telegram.org/bot123456:ABCdef_ghi-jkl/method failed")
        assertFalse(out.contains("ABCdef"))
        assertTrue(out.contains("[redacted]") || out.contains("[secret]"))
    }
}
