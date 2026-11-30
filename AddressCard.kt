package com.example.dtek.ui.theme

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.RowScope
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Delete
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import com.example.dtek.model.Address
import com.example.dtek.model.PowerStatus

@Composable
fun AddressCard(
    address: Address,
    status: PowerStatus?,
    modifier: Modifier = Modifier,
    onAddressClicked: (() -> Unit)? = null,
    onAddressDeleted: (() -> Unit)? = null
) {
    val grey = MaterialTheme.colorScheme.onSurfaceVariant
    val (label, color) = when {
        status == null -> "Перевірка…" to grey
        status.isOn == true -> "💡 Світло є" to Color(0xFF2E7D32)
        status.isOn == false -> "🔌 Світла немає" to Color(0xFFC62828)
        else -> "❔ Невідомо" to grey
    }

    Card(
        shape = RoundedCornerShape(size = 6.dp),
        elevation = CardDefaults.cardElevation(defaultElevation = 8.dp),
        modifier = modifier.clickable { onAddressClicked?.invoke() }
    ) {
        Row(modifier = Modifier.padding(all = 8.dp)) {
            Column(modifier = Modifier.padding(all = 8.dp).weight(1f)) {
                Text(text = address.city)
                val details = listOf(address.street, address.num)
                    .filter { it.isNotEmpty() }.joinToString(", ")
                if (details.isNotEmpty()) Text(text = details)
                Spacer(modifier = Modifier.height(6.dp))
                Text(text = label, color = color, fontWeight = FontWeight.Bold)
                if (status != null && status.note.isNotEmpty()) Text(text = status.note)
            }
            if (onAddressDeleted != null) {
                DeleteAddressButton(onAddressDeleted)
            }
        }
    }
}

@Composable
private fun RowScope.DeleteAddressButton(onClick: () -> Unit) {
    IconButton(onClick = onClick, modifier = Modifier.align(Alignment.CenterVertically)) {
        Icon(imageVector = Icons.Rounded.Delete, contentDescription = "delete Address")
    }
}
