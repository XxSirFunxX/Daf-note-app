package com.example.ui.dialogs

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import com.example.model.ScorePage
import com.example.model.StaffMeter

@Composable
fun StaffMeterDialog(
    page: ScorePage,
    initialStaff: Int,
    onDismiss: () -> Unit,
    onSave: (Int, String) -> Boolean
) {
    val count = page.stavesCount.coerceAtLeast(1)
    var staffIndex by remember(page.id, initialStaff) {
        mutableStateOf(initialStaff.coerceIn(0, count - 1))
    }
    val currentMeter = page.staffMeters.getOrNull(staffIndex)
    var value by remember(page.id, staffIndex, currentMeter) {
        mutableStateOf(currentMeter ?: StaffMeter.DEFAULT.toString())
    }
    var failed by remember(page.id, staffIndex, value) { mutableStateOf(false) }
    val meter = StaffMeter.parse(value)

    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("میزان‌نمای ردیف چهارخطی") },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    TextButton(onClick = { staffIndex-- }, enabled = staffIndex > 0) { Text("قبلی") }
                    Text("ردیف ${staffIndex + 1} از $count")
                    TextButton(onClick = { staffIndex++ }, enabled = staffIndex < count - 1) { Text("بعدی") }
                }
                OutlinedTextField(
                    value = value,
                    onValueChange = { value = it },
                    label = { Text("میزان‌نما، مثل ۲/۴ یا ۶/۸") },
                    singleLine = true,
                    isError = failed || (value.isNotBlank() && meter == null),
                    modifier = Modifier.fillMaxWidth(),
                    supportingText = {
                        if (failed) Text("نت‌ها و خطوط میزان موجود با میزان‌نمای انتخاب‌شده قابل میزان‌بندی نیستند.")
                        else if (currentMeter == null) Text("اعمال میزان‌نما، ورود ریتمیک را برای این ردیف فعال می‌کند.")
                    }
                )
            }
        },
        confirmButton = {
            TextButton(
                enabled = meter != null,
                onClick = {
                    if (onSave(staffIndex, value)) onDismiss() else failed = true
                }
            ) { Text("اعمال") }
        },
        dismissButton = { TextButton(onClick = onDismiss) { Text("بستن") } }
    )
}
