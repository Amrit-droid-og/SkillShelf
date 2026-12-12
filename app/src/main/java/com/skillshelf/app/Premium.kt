// Premium: pay by UPI, unlock with the receipt's reference number.
package com.skillshelf.app

import android.content.ClipData
import android.content.ClipboardManager
import android.content.Intent
import android.net.Uri
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Modifier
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

@Composable
fun PremiumScreen(store: Store, onBack: () -> Unit) {
    val context = LocalContext.current
    var code by rememberSaveable { mutableStateOf("") }
    Page("SkillShelf Premium", onBack) { pad ->
        Column(Modifier.padding(pad).fillMaxSize().verticalScroll(rememberScrollState()).padding(20.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
            if (store.premium) {
                Text("Premium is unlocked. Thank you!", style = MaterialTheme.typography.titleLarge)
                Text("Output styles and skill stacks are on the Fire screen. The Pro skills are in your library.")
                return@Column
            }
            Text("₹$PRICE, one time", style = MaterialTheme.typography.headlineMedium)
            Text("• Output styles: Concise, Step by step, Critic, Ask first\n• Skill stacks: save a skill combination and load it in one tap\n• 5 Pro skills: deep research, debugging, decisions, résumé, email")
            Text("1. Pay", style = MaterialTheme.typography.titleMedium)
            Button(
                {
                    val uri = Uri.parse("upi://pay?pa=$UPI_ID&pn=SkillShelf&am=$PRICE.00&cu=INR&tn=SkillShelf%20Premium")
                    runCatching { context.startActivity(Intent.createChooser(Intent(Intent.ACTION_VIEW, uri), "Pay with")) }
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
            Text("2. Unlock", style = MaterialTheme.typography.titleMedium)
            OutlinedTextField(
                code, { code = it }, Modifier.fillMaxWidth(),
                label = { Text("12-digit UPI reference (UTR) from the receipt") },
                singleLine = true, keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
            )
            Button({ store.unlock(code) }, Modifier.fillMaxWidth(), enabled = code.isNotBlank()) { Text("Unlock Premium") }
        }
    }
}
