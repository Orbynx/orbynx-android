package com.orbynx.orbynx_android.communication

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawingPadding
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.unit.dp
import com.orbynx.orbynx_android.R
import com.orbynx.orbynx_android.shared.IconTile
import com.orbynx.orbynx_android.shared.PrimaryButton
import com.orbynx.orbynx_android.shared.RoundIconButton
import com.orbynx.orbynx_android.shared.StatusPill
import com.orbynx.orbynx_android.shared.Theme
import com.orbynx.orbynx_android.shared.card

/** One message sent to the Mac, and what came back. */
data class TestMessage(val id: Int, val text: String, val result: Result) {
    sealed interface Result {
        data object Waiting : Result

        /** The Mac sent back exactly the same text. */
        data class Echoed(val millis: Long) : Result
        data class Failed(val reason: String) : Result
    }
}

/** Sends messages over the open connection and shows the Mac's echoes. */
@Composable
fun ConnectionTestScreen(
    connection: ConnectionState,
    messages: List<TestMessage>,
    onSend: (String) -> Unit,
    onScanAgain: () -> Unit,
    onClose: () -> Unit,
) {
    val list = rememberLazyListState()
    LaunchedEffect(messages) { if (messages.isNotEmpty()) list.animateScrollToItem(messages.size) }

    Column(Modifier.fillMaxSize().safeDrawingPadding()) {
        Row(
            Modifier.fillMaxWidth().padding(horizontal = 24.dp, vertical = 12.dp),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically,
        ) {
            RoundIconButton(R.drawable.ic_back, "Disconnect and go back", onClose)
            when (connection) {
                is ConnectionState.Connected -> StatusPill("Connected", Theme.success)
                ConnectionState.Connecting -> StatusPill("Connecting", Theme.warning)
                is ConnectionState.Disconnected -> StatusPill("Disconnected", Theme.danger)
            }
        }
        LazyColumn(
            Modifier.weight(1f).fillMaxWidth().padding(horizontal = 24.dp),
            state = list,
            verticalArrangement = Arrangement.spacedBy(18.dp),
        ) {
            item {
                Column(Modifier.padding(top = 12.dp, bottom = 8.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Text("Connection test", style = Theme.display, color = Theme.palette.ink)
                    Text(
                        "Your Mac sends every message straight back. This connection is not encrypted yet, so don't send anything private.",
                        style = Theme.body,
                        color = Theme.secondaryInk,
                    )
                }
            }
            items(messages, key = { it.id }) { MessageRow(it) }
            item { Spacer(Modifier) }
        }
        if (connection is ConnectionState.Disconnected) {
            Column(
                Modifier.fillMaxWidth().padding(24.dp).card().padding(20.dp),
                verticalArrangement = Arrangement.spacedBy(16.dp),
            ) {
                Row(horizontalArrangement = Arrangement.spacedBy(14.dp), verticalAlignment = Alignment.CenterVertically) {
                    IconTile(R.drawable.ic_alert)
                    Column {
                        Text(connection.error?.message ?: "The connection ended.", style = Theme.title, color = Theme.palette.ink)
                        Text("The Mac hangs up after 30 quiet seconds.", style = Theme.caption, color = Theme.secondaryInk)
                    }
                }
                PrimaryButton("Scan a New Code", onScanAgain, Modifier.fillMaxWidth(), R.drawable.ic_scan)
            }
        } else {
            MessageInput(onSend)
        }
    }
}

@Composable
private fun MessageRow(message: TestMessage) {
    Column(Modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(8.dp)) {
        Text(
            message.text,
            Modifier
                .align(Alignment.End)
                .widthIn(max = 290.dp)
                .background(Theme.palette.gradient, RoundedCornerShape(20.dp, 20.dp, 6.dp, 20.dp))
                .padding(horizontal = 16.dp, vertical = 11.dp),
            style = Theme.body,
            color = Color.White,
        )
        when (val result = message.result) {
            TestMessage.Result.Waiting -> Text("Waiting for the Mac…", style = Theme.caption, color = Theme.tertiaryInk)
            is TestMessage.Result.Failed -> Text(result.reason, style = Theme.caption, color = Theme.danger)
            is TestMessage.Result.Echoed -> {
                val shape = RoundedCornerShape(20.dp, 20.dp, 20.dp, 6.dp)
                Text(
                    message.text,
                    Modifier
                        .widthIn(max = 290.dp)
                        .background(Theme.subtleSurface, shape)
                        .border(1.dp, Theme.hairline, shape)
                        .padding(horizontal = 16.dp, vertical = 11.dp),
                    style = Theme.body,
                    color = Theme.palette.ink,
                )
                Text("Same text back in ${result.millis} ms", style = Theme.caption, color = Theme.success)
            }
        }
    }
}

@Composable
private fun MessageInput(onSend: (String) -> Unit) {
    var text by rememberSaveable { mutableStateOf("") }
    val send = {
        if (text.isNotBlank()) {
            onSend(text)
            text = ""
        }
    }
    Row(
        Modifier.fillMaxWidth().padding(horizontal = 24.dp, vertical = 14.dp),
        horizontalArrangement = Arrangement.spacedBy(10.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        val shape = RoundedCornerShape(24.dp)
        BasicTextField(
            text,
            { text = it },
            Modifier.weight(1f),
            textStyle = Theme.body.copy(color = Theme.palette.ink),
            singleLine = true,
            keyboardOptions = KeyboardOptions(imeAction = ImeAction.Send),
            keyboardActions = KeyboardActions(onSend = { send() }),
            cursorBrush = SolidColor(Theme.palette.primary),
            decorationBox = { field ->
                Box(
                    Modifier
                        .heightIn(min = 48.dp)
                        .background(Theme.subtleSurface, shape)
                        .border(1.dp, Theme.hairline, shape)
                        .padding(horizontal = 18.dp),
                    contentAlignment = Alignment.CenterStart,
                ) {
                    if (text.isEmpty()) Text("Type a message", style = Theme.body, color = Theme.tertiaryInk)
                    field()
                }
            },
        )
        RoundIconButton(
            R.drawable.ic_send,
            "Send",
            send,
            enabled = text.isNotBlank(),
            tint = Color.White,
            background = Theme.palette.gradient,
        )
    }
}
