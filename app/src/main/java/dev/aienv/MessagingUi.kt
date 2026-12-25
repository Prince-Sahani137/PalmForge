package dev.aienv

import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun ChannelState(vm: ChatModel, channel: String, component: RuntimeComponent, onStart: () -> Unit, onStop: () -> Unit) {
    val colors = MaterialTheme.colorScheme
    val state = RuntimeSupervisor.get(component)
    val running = state.state == "Starting" || state.state == "Running"
    val code = vm.pairCodes[channel]
    Panel {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Column(Modifier.weight(1f)) {
                Text("Status: ${state.state}", style = MaterialTheme.typography.labelMedium,
                    color = if (state.state == "Running") colors.primary else if (state.state == "Error") colors.error else colors.onSurfaceVariant)
                if (state.detail.isNotEmpty()) Text(state.detail, color = colors.onSurfaceVariant, style = MaterialTheme.typography.labelSmall)
            }
            if (running) OutlinedButton(onStop) { Text("Stop") }
            else Button(onStart) { Text("Start") }
        }
        if (channel == TG) {
            Text("Receives messages by long polling from api.telegram.org. Only paired chats get a reply.",
                color = colors.onSurfaceVariant, style = MaterialTheme.typography.bodySmall)
            Text("Paired chats (${vm.peers.count { it.channel == TG }})", style = MaterialTheme.typography.labelMedium)
        } else {
            Text("Sends replies with the WhatsApp Cloud API. Receiving needs an HTTPS relay webhook (see relay/whatsapp-relay.js and docs/MESSAGING.md).",
                color = colors.onSurfaceVariant, style = MaterialTheme.typography.bodySmall)
            Text("Paired numbers (${vm.peers.count { it.channel == WA }})", style = MaterialTheme.typography.labelMedium)
        }
        if (vm.peers.none { it.channel == channel }) Text("Nobody is paired yet. Create a pairing code and send /pair CODE from the chat.",
            color = colors.onSurfaceVariant, style = MaterialTheme.typography.bodySmall)
        vm.peers.filter { it.channel == channel }.forEach { p ->
            Row(verticalAlignment = Alignment.CenterVertically) {
                Column(Modifier.weight(1f)) {
                    Text(p.label.ifEmpty { p.peerId }, style = MaterialTheme.typography.bodySmall)
                    Text(p.peerId, color = colors.onSurfaceVariant, style = MaterialTheme.typography.labelSmall, fontFamily = FontFamily.Monospace, fontSize = 11.sp)
                }
                TextButton({ vm.revokePeer(channel, p.peerId) }) { Text("Revoke") }
            }
        }
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
            if (code == null) {
                OutlinedButton({ vm.createPairCode(channel) }) { Text("New pairing code") }
            } else {
                val until = SimpleDateFormat("HH:mm", Locale.getDefault()).format(Date(code.second))
                Column(Modifier.weight(1f)) {
                    Text("Pairing code: ${code.first}", style = MaterialTheme.typography.titleMedium, fontFamily = FontFamily.Monospace)
                    Text("Valid until $until, one use. Send \"/pair ${code.first}\" to the ${if (channel == TG) "bot" else "business number"}.",
                        color = colors.onSurfaceVariant, style = MaterialTheme.typography.labelSmall)
                }
                TextButton({ vm.createPairCode(channel) }) { Text("New code") }
            }
        }
        if (vm.peers.any { it.channel == channel } || code != null) {
            TextButton({ vm.revokeAllPeers(channel) }) { Text("Revoke all and clear codes") }
        }
    }
    ChannelLinks(vm, channel)
}

/** Lists the conversations created by a channel and lets the user move each into a project. */
@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun ChannelLinks(vm: ChatModel, channel: String) {
    val colors = MaterialTheme.colorScheme
    val mine = vm.links.filter { it.channel == channel }
    if (mine.isEmpty()) return
    Text("Conversations", style = MaterialTheme.typography.labelMedium, color = colors.onSurfaceVariant)
    mine.forEach { link ->
        val projName = vm.projects.firstOrNull { it.id == link.projectId }?.name
        Panel {
            Text((vm.chats.firstOrNull { it.id == link.conversationId }?.title ?: "Chat").take(60), style = MaterialTheme.typography.bodySmall)
            Text("${link.channel} · ${link.peerId} · project: ${projName ?: "none"}", color = colors.onSurfaceVariant, style = MaterialTheme.typography.labelSmall)
            if (vm.projects.isNotEmpty()) {
                FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    Pill("No project", selected = link.projectId.isEmpty()) { vm.setLinkProject(link, "") }
                    vm.projects.forEach { p -> Pill(p.name, selected = link.projectId == p.id) { vm.setLinkProject(link, p.id) } }
                }
            }
            Text("The conversation appears in PalmForge's chat list. Open it there to read the full history.",
                color = colors.onSurfaceVariant, style = MaterialTheme.typography.labelSmall)
        }
    }
}

@Composable
private fun TelegramCard(vm: ChatModel) {
    var token by remember { mutableStateOf("") }
    var saved by remember { mutableStateOf(vm.settings.hasSecret("telegram:token")) }
    Panel {
        Text("Telegram", style = MaterialTheme.typography.titleMedium)
        Text("Create a bot with @BotFather and paste its token. It is stored encrypted in the vault; only Telegram's API receives it.",
            color = MaterialTheme.colorScheme.onSurfaceVariant, style = MaterialTheme.typography.bodySmall)
        OutlinedTextField(token, { token = it }, Modifier.fillMaxWidth(),
            label = { Text(if (saved) "Replace bot token (saved)" else "Bot token (123456:ABC…)") },
            singleLine = true, visualTransformation = PasswordVisualTransformation())
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            Button({ if (token.isNotBlank()) { vm.settings.setSecret("telegram:token", token.trim()); token = ""; saved = true; vm.notice = "Telegram token saved." } }) { Text("Save token") }
            if (saved) TextButton({ vm.stopTelegram(); vm.settings.removeSecret("telegram:token"); saved = false; vm.notice = "Telegram token removed." }) { Text("Remove") }
        }
        ChannelState(vm, TG, RuntimeComponent.TELEGRAM, { vm.startTelegram() }, { vm.stopTelegram() })
    }
}

@Composable
private fun WhatsAppCard(vm: ChatModel) {
    var phoneId by remember { mutableStateOf(vm.settings.whatsappPhoneId) }
    var token by remember { mutableStateOf("") }
    var tokenSaved by remember { mutableStateOf(vm.settings.hasSecret("whatsapp:token")) }
    var relayUrl by remember { mutableStateOf(vm.settings.whatsappRelayUrl) }
    var relaySecret by remember { mutableStateOf("") }
    var secretSaved by remember { mutableStateOf(vm.settings.hasSecret("whatsapp:relay")) }
    Panel {
        Text("WhatsApp (Cloud API)", style = MaterialTheme.typography.titleMedium)
        Text("From your Meta app: WhatsApp Business phone number id and a permanent access token. Phone numbers are stored as settings; the token and relay secret are encrypted in the vault.",
            color = MaterialTheme.colorScheme.onSurfaceVariant, style = MaterialTheme.typography.bodySmall)
        OutlinedTextField(phoneId, { phoneId = it }, Modifier.fillMaxWidth(), label = { Text("Phone number id") }, singleLine = true)
        OutlinedTextField(token, { token = it }, Modifier.fillMaxWidth(),
            label = { Text(if (tokenSaved) "Replace access token (saved)" else "Cloud API access token") },
            singleLine = true, visualTransformation = PasswordVisualTransformation())
        OutlinedTextField(relayUrl, { relayUrl = it }, Modifier.fillMaxWidth(),
            label = { Text("Relay URL (https://… for receiving replies)") }, singleLine = true)
        OutlinedTextField(relaySecret, { relaySecret = it }, Modifier.fillMaxWidth(),
            label = { Text(if (secretSaved) "Replace relay secret (saved)" else "Relay secret") },
            singleLine = true, visualTransformation = PasswordVisualTransformation())
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            Button({
                vm.settings.whatsappPhoneId = phoneId
                vm.settings.whatsappRelayUrl = relayUrl
                if (token.isNotBlank()) { vm.settings.setSecret("whatsapp:token", token.trim()); token = ""; tokenSaved = true }
                if (relaySecret.isNotBlank()) { vm.settings.setSecret("whatsapp:relay", relaySecret.trim()); relaySecret = ""; secretSaved = true }
                vm.notice = "WhatsApp settings saved."
            }) { Text("Save") }
            if (tokenSaved || secretSaved) TextButton({
                vm.stopWhatsApp(); vm.settings.removeSecret("whatsapp:token"); vm.settings.removeSecret("whatsapp:relay")
                tokenSaved = false; secretSaved = false; vm.notice = "WhatsApp secrets removed."
            }) { Text("Remove secrets") }
        }
        ChannelState(vm, WA, RuntimeComponent.WHATSAPP, { vm.startWhatsApp() }, { vm.stopWhatsApp() })
    }
}

@Composable
fun ColumnScope.MessagingScreen(vm: ChatModel) {
    val colors = MaterialTheme.colorScheme
    LaunchedEffect(Unit) { vm.refreshMessaging() }
    Column(Modifier.weight(1f).verticalScroll(rememberScrollState()).padding(vertical = 8.dp), Arrangement.spacedBy(8.dp)) {
        Text("Messaging gateway", style = MaterialTheme.typography.titleLarge)
        Text("Chat with PalmForge from Telegram or WhatsApp. Gateways run while the app process is alive (including briefly in the background); Android may stop them when the app is closed. Messages go through the shared permission engine: MCP tools used from a gateway appear as approval prompts in PalmForge and are recorded in the audit log.",
            color = colors.onSurfaceVariant, style = MaterialTheme.typography.bodySmall)
        TelegramCard(vm)
        WhatsAppCard(vm)
        Text("Someone can only talk to the bot after you pair them with a one-time code. Unpaired chats are ignored; they get at most one reply every five minutes telling them the bot is private. Revoking a peer removes its access and its chat link immediately.",
            color = colors.onSurfaceVariant, style = MaterialTheme.typography.labelSmall)
    }
}
