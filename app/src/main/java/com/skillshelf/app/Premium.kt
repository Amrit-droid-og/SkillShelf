// Premium: pay by UPI, send the request, unlock with the signed licence the seller sends back.
package com.skillshelf.app

import android.content.ClipData
import android.content.ClipboardManager
import android.content.Intent
import android.net.Uri
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextAlign
import kotlinx.coroutines.delay
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp

private const val UPI_ID = "amritpanda@fam"
private const val PRICE = "29"

/** Label to instruction added to the bundle. */
val STYLES = listOf(
    "Concise" to "Be brief: lead with the answer, no preamble, no repetition.",
    "Step by step" to "Work through the task in numbered steps and show the reasoning behind each.",
    "Critic" to "After answering, critique your answer as a strict expert and then give an improved version.",
    "Ask first" to "Before doing the task, ask me the questions you need answered to do it well.",
)

/** Feature to (free, premium). */
private val PLANS = listOf(
    "Fire a skill" to ("✓" to "✓"),
    "Skills in library" to ("$FREE_LIMIT" to "∞"),
    "Several skills in one prompt" to ("—" to "✓"),
    "Output styles" to ("—" to "✓"),
    "Skill stacks" to ("—" to "✓"),
    "5 Pro skills" to ("—" to "✓"),
    "AI assistant (your key)" to ("✓" to "✓"),
    "Support the creator ♥" to ("—" to "✓"),
)

@Composable
fun Comparison() {
    var shown by remember { mutableIntStateOf(0) }
    LaunchedEffect(Unit) {
        while (shown <= PLANS.size) { delay(70); shown++ }
    }
    @Composable
    fun line(label: String, free: String, paid: String, style: androidx.compose.ui.text.TextStyle) =
        Row(Modifier.fillMaxWidth().padding(vertical = 9.dp).semantics(mergeDescendants = true) {}) {
            Text(label, Modifier.weight(1f), style = style)
            Text(free, Modifier.width(56.dp), style = style, textAlign = TextAlign.Center)
            Text(paid, Modifier.width(72.dp), style = style, textAlign = TextAlign.Center, color = MaterialTheme.colorScheme.primary)
        }
    Card(Modifier.fillMaxWidth()) {
        Column(Modifier.padding(12.dp)) {
            line("", "Free", "Premium", MaterialTheme.typography.titleSmall)
            PLANS.forEachIndexed { i, (label, plan) ->
                val alpha by animateFloatAsState(if (i < shown) 1f else 0f, label = "row")
                Box(Modifier.graphicsLayer { this.alpha = alpha; translationX = (1 - alpha) * 60f }) {
                    line(label, plan.first, plan.second, MaterialTheme.typography.bodyMedium)
                }
            }
        }
    }
}

/** Shown once, after the first-run guide. */
@Composable
fun OfferScreen(onSkip: () -> Unit, onContinue: () -> Unit) {
    Column(Modifier.fillMaxSize().safeDrawingPadding().padding(16.dp)) {
        TextButton(onSkip, Modifier.align(Alignment.End).alpha(0.6f)) { Text("Skip") }
        Column(Modifier.weight(1f).verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(16.dp)) {
            Text("Do more with Premium", style = MaterialTheme.typography.headlineMedium)
            Text("₹$PRICE once. No subscription.", color = MaterialTheme.colorScheme.onSurfaceVariant)
            Comparison()
        }
        Button(onContinue, Modifier.fillMaxWidth().padding(top = 12.dp)) { Text("Continue") }
    }
}

@Composable
fun PremiumScreen(store: Store, onBack: () -> Unit) {
    val context = LocalContext.current
    var code by rememberSaveable { mutableStateOf("") }
    var utr by rememberSaveable { mutableStateOf("") }
    val auto = KEY_SERVICE_URL.isNotEmpty()
    val pay = rememberLauncherForActivityResult(ActivityResultContracts.StartActivityForResult()) { result ->
        val ref = upiRef(result.data?.getStringExtra("response").orEmpty())
        if (ref != null) {
            utr = ref
            if (auto) store.claim(ref)
        }
    }
    Page("SkillShelf Premium", onBack) { pad ->
        Column(Modifier.padding(pad).fillMaxSize().verticalScroll(rememberScrollState()).padding(20.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
            if (store.premium) {
                Text("Premium is unlocked. Thank you!", style = MaterialTheme.typography.titleLarge)
                Text("Output styles and skill stacks are on the Fire screen. The Pro skills are in your library.")
                return@Column
            }
            Text("₹$PRICE, one time", style = MaterialTheme.typography.headlineMedium)
            Comparison()
            Text("1. Pay", style = MaterialTheme.typography.titleMedium)
            Button(
                {
                    val uri = Uri.parse("upi://pay?pa=$UPI_ID&pn=SkillShelf&am=$PRICE.00&cu=INR&tn=SkillShelf%20${store.deviceCode}")
                    runCatching { pay.launch(Intent.createChooser(Intent(Intent.ACTION_VIEW, uri), "Pay with")) }
                        .onFailure { store.say("No UPI app found. Pay $UPI_ID from any phone.") }
                },
                Modifier.fillMaxWidth(),
            ) { Text("Pay ₹$PRICE with UPI") }
            OutlinedButton(
                {
                    context.getSystemService(ClipboardManager::class.java).setPrimaryClip(ClipData.newPlainText("UPI ID", UPI_ID))
                    store.say("UPI ID copied")
                },
                Modifier.fillMaxWidth(),
            ) { Text("Copy UPI ID: $UPI_ID") }
            Text("If your UPI app declines the button, send ₹$PRICE to the ID by hand.", style = MaterialTheme.typography.bodySmall)
            Text(if (auto) "2. Unlock" else "2. Send your request", style = MaterialTheme.typography.titleMedium)
            Text("Your device code: ${store.deviceCode}", style = MaterialTheme.typography.bodyMedium)
            OutlinedTextField(
                utr, { utr = it }, Modifier.fillMaxWidth(),
                label = { Text("12-digit UPI reference (UTR) from the receipt") },
                singleLine = true, keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
            )
            if (auto) {
                Button({ store.claim(utrOf(utr)!!) }, Modifier.fillMaxWidth(), enabled = utrOf(utr) != null && !store.claiming) {
                    Text(if (store.claiming) "Confirming your payment…" else "Unlock Premium")
                }
                Text("It usually unlocks by itself within a minute of paying.", style = MaterialTheme.typography.bodySmall)
            } else {
            Button(
                {
                    val text = "SkillShelf Premium request\nDevice code: ${store.deviceCode}\nUTR: ${utrOf(utr)}"
                    val send = Intent(Intent.ACTION_SEND).setType("text/plain").putExtra(Intent.EXTRA_TEXT, text)
                    runCatching { context.startActivity(Intent.createChooser(send, "Send to the creator")) }
                },
                Modifier.fillMaxWidth(), enabled = utrOf(utr) != null,
            ) { Text("Send request to the creator") }
            Text("The creator checks the payment and sends you a licence. It works only on this phone.", style = MaterialTheme.typography.bodySmall)
            }
            Text(if (auto) "Have a licence?" else "3. Unlock", style = MaterialTheme.typography.titleMedium)
            OutlinedTextField(code, { code = it }, Modifier.fillMaxWidth(), label = { Text("Paste your licence") }, maxLines = 3)
            Button({ store.unlock(code) }, Modifier.fillMaxWidth(), enabled = code.isNotBlank()) { Text("Use licence") }
        }
    }
}
