package app.veil.ui.feature

import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.Button
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import app.veil.ui.ChatViewModel
import app.veil.ui.widget.ScreenTopBar
import com.journeyapps.barcodescanner.ScanContract
import com.journeyapps.barcodescanner.ScanOptions

@Composable
fun AddContactScreen(viewModel: ChatViewModel) {
    var pasted by remember { mutableStateOf("") }
    val busy by viewModel.busy.collectAsStateWithLifecycle()
    val scanner = rememberLauncherForActivityResult(ScanContract()) { result ->
        result.contents?.takeIf { it.isNotBlank() }?.let(viewModel::importInvite)
    }
    Column(Modifier.fillMaxSize()) {
        ScreenTopBar("Add a contact", onBack = viewModel::goBack)
        Column(
            Modifier.weight(1f).fillMaxWidth().padding(20.dp),
            verticalArrangement = Arrangement.spacedBy(14.dp)
        ) {
            Button(onClick = {
                scanner.launch(ScanOptions().setDesiredBarcodeFormats(com.google.zxing.BarcodeFormat.QR_CODE.name).setPrompt("Scan a Veil invite").setBeepEnabled(false).setOrientationLocked(false))
            }) { Text("Scan invite QR") }
            Text("Or paste the signed invite text. Never accept an invite from an unknown source.")
            OutlinedTextField(
                value = pasted,
                onValueChange = { pasted = it.take(32_768) },
                label = { Text("Signed invite") },
                modifier = Modifier.fillMaxWidth()
            )
            Button(onClick = { viewModel.importInvite(pasted) }, enabled = pasted.isNotBlank() && !busy) { Text("Import invite") }
        }
    }
}
