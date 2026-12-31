package com.chessbook.app.ui.screens

import android.util.Patterns
import androidx.activity.compose.BackHandler
import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.animateContentSize
import androidx.compose.animation.core.*
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.slideInVertically
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsPressedAsState
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.drawscope.clipPath
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.chessbook.app.data.Account
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlin.math.PI
import kotlin.math.sin

private const val OTP_LENGTH = 6 // change if your OTP service sends a different length

/** Login page first; every move between pages happens behind a liquid wave. */
@Composable
fun AuthGate(content: @Composable () -> Unit) {
    val ctx = LocalContext.current
    remember { Account.init(ctx) }
    val scope = rememberCoroutineScope()
    val lead = remember { Animatable(0f) }
    val tail = remember { Animatable(0f) }
    var moving by remember { mutableStateOf(false) }

    val wave: (() -> Unit) -> Unit = { change ->
        if (!moving) scope.launch {
            moving = true
            lead.snapTo(0f); tail.snapTo(0f)
            lead.animateTo(1f, tween(420, easing = FastOutSlowInEasing))
            change()
            delay(90)
            tail.animateTo(1f, tween(480, easing = FastOutSlowInEasing))
            moving = false
        }
    }

    Box(Modifier.fillMaxSize()) {
        if (Account.entered) content() else LoginScreen(wave)
        if (moving) {
            val color = MaterialTheme.colorScheme.primary
            val glow = MaterialTheme.colorScheme.tertiary
            Canvas(
                Modifier.fillMaxSize().pointerInput(Unit) {
                    awaitPointerEventScope { while (true) awaitPointerEvent().changes.forEach { it.consume() } }
                },
            ) {
                val amp = size.width * 0.18f
                fun edge(p: Float, y: Float): Float {
                    val t = y / size.height * 2f * PI.toFloat()
                    return -amp * 1.5f + p * (size.width + amp * 3f) +
                        amp * (0.65f * sin(t * 1.3f + p * 5f) + 0.35f * sin(t * 2.7f - p * 7f))
                }
                fun band(shift: Float) = Path().apply {
                    val steps = 40
                    for (i in 0..steps) {
                        val y = size.height * i / steps
                        val x = edge(lead.value, y) + shift
                        if (i == 0) moveTo(x, y) else lineTo(x, y)
                    }
                    for (i in steps downTo 0) {
                        val y = size.height * i / steps
                        lineTo(if (tail.value == 0f) -amp * 3f else edge(tail.value, y) - shift, y)
                    }
                    close()
                }
                drawPath(band(amp * 0.35f), glow.copy(alpha = 0.55f))
                drawPath(band(0f), color)
            }
        }
    }
}

@Composable
private fun LoginScreen(wave: (() -> Unit) -> Unit) {
    val ctx = LocalContext.current
    val focus = LocalFocusManager.current
    val scope = rememberCoroutineScope()

    // Saved, so the code page survives a trip to Gmail.
    var email by rememberSaveable { mutableStateOf("") }
    var codeId by rememberSaveable { mutableStateOf<String?>(null) }
    var ticket by rememberSaveable { mutableStateOf<String?>(null) }
    var onCodePage by rememberSaveable { mutableStateOf(false) }
    var otp by rememberSaveable { mutableStateOf("") }
    var wait by rememberSaveable { mutableIntStateOf(0) }
    var busy by remember { mutableStateOf(false) }
    var done by remember { mutableStateOf(false) }
    var error by remember { mutableStateOf<String?>(null) }
    val shake = remember { Animatable(0f) }

    fun fail(t: Throwable) {
        error = t.message ?: "No internet connection."
        scope.launch {
            shake.animateTo(0f, keyframes {
                durationMillis = 420
                -24f at 60; 20f at 140; -14f at 220; 8f at 300
            })
        }
    }

    fun send(resend: Boolean) {
        if (busy) return
        val address = email.trim()
        if (!Patterns.EMAIL_ADDRESS.matcher(address).matches()) return fail(Exception("Enter a valid email address"))
        focus.clearFocus()
        busy = true; error = null
        scope.launch {
            val previous = if (resend) Account.Code(codeId!!, ticket!!) else null
            Account.sendCode(address, previous).onSuccess {
                codeId = it.id; ticket = it.ticket; otp = ""; wait = 30
                if (!resend) wave { onCodePage = true }
            }.onFailure { fail(it) }
            busy = false
        }
    }

    fun check() {
        if (busy || otp.length != OTP_LENGTH) return
        focus.clearFocus()
        busy = true; error = null
        scope.launch {
            val address = email.trim().lowercase()
            Account.verify(ctx, address, Account.Code(codeId!!, ticket!!), otp).onSuccess {
                done = true
                delay(900)
                wave { Account.finishLogin(ctx, address) }
            }.onFailure { otp = ""; busy = false; fail(it) }
        }
    }

    fun back() = wave { onCodePage = false; otp = ""; error = null }

    BackHandler(onCodePage && !done) { back() }
    LaunchedEffect(wait) { if (wait > 0) { delay(1000); wait-- } }

    val colors = MaterialTheme.colorScheme
    Column(
        Modifier.fillMaxSize().background(colors.background).imePadding().verticalScroll(rememberScrollState()),
        horizontalAlignment = Alignment.CenterHorizontally,
    ) {
        ChessHero()
        Column(
            Modifier.widthIn(max = 440.dp).fillMaxWidth().padding(horizontal = 28.dp, vertical = 12.dp)
                .navigationBarsPadding().graphicsLayer { translationX = shake.value }.animateContentSize(),
            verticalArrangement = Arrangement.spacedBy(14.dp),
            horizontalAlignment = Alignment.CenterHorizontally,
        ) {
            AnimatedContent(
                targetState = onCodePage,
                transitionSpec = { (fadeIn(tween(350)) + slideInVertically { it / 6 }) togetherWith fadeOut(tween(150)) },
                label = "page",
            ) { codePage ->
                Column(
                    verticalArrangement = Arrangement.spacedBy(14.dp),
                    horizontalAlignment = Alignment.CenterHorizontally,
                ) {
                    Text(
                        if (done) "You're in" else if (codePage) "Check your email" else "Chess-Book",
                        style = MaterialTheme.typography.headlineMedium, color = colors.onBackground,
                    )
                    Text(
                        if (codePage) "We sent a code to ${email.trim()}" else "Log in to keep your Premium on any phone.",
                        color = colors.onSurfaceVariant, textAlign = TextAlign.Center,
                    )
                    if (done) {
                        SuccessTick()
                    } else if (codePage) {
                        OtpBoxes(otp) { otp = it; error = null; if (it.length == OTP_LENGTH) check() }
                        BigButton("Verify and log in", busy, otp.length == OTP_LENGTH) { check() }
                        Row {
                            TextButton(onClick = { back() }, enabled = !busy) { Text("Change email") }
                            TextButton(onClick = { send(true) }, enabled = !busy && wait == 0) {
                                Text(if (wait > 0) "Resend in ${wait}s" else "Resend code")
                            }
                        }
                    } else {
                        OutlinedTextField(
                            value = email, onValueChange = { email = it; error = null },
                            label = { Text("Email address") }, singleLine = true,
                            shape = RoundedCornerShape(16.dp),
                            keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Email),
                            modifier = Modifier.fillMaxWidth(),
                        )
                        BigButton("Send code", busy, email.isNotBlank()) { send(false) }
                        TextButton(onClick = { wave { Account.continueAsGuest(ctx) } }, enabled = !busy) {
                            Text("Continue as guest")
                        }
                    }
                }
            }
            error?.let { Text(it, color = colors.error, textAlign = TextAlign.Center) }
        }
    }
}

/** Board tiles and floating pieces inside a slowly flowing liquid shape. */
@Composable
private fun ChessHero() {
    val colors = MaterialTheme.colorScheme
    val loop = rememberInfiniteTransition(label = "hero")
    val t by loop.animateFloat(0f, 2f * PI.toFloat(), infiniteRepeatable(tween(6000, easing = LinearEasing)), label = "t")
    val drop = remember { Animatable(0f) }
    LaunchedEffect(Unit) { drop.animateTo(1f, spring(dampingRatio = 0.65f, stiffness = 80f)) }

    Box(Modifier.fillMaxWidth().height(300.dp), contentAlignment = Alignment.Center) {
        Canvas(Modifier.fillMaxSize()) {
            val base = size.height * 0.86f * drop.value
            val liquid = Path().apply {
                moveTo(0f, 0f); lineTo(size.width, 0f)
                for (i in 40 downTo 0) {
                    val x = size.width * i / 40
                    val a = i / 40f * 2f * PI.toFloat()
                    lineTo(x, base + 22.dp.toPx() * sin(a + t) + 9.dp.toPx() * sin(a * 2.3f - t * 2f))
                }
                close()
            }
            drawPath(liquid, colors.surfaceVariant)
            clipPath(liquid) {
                val cell = size.width / 8
                for (r in 0..7) for (c in 0..7) if ((r + c) % 2 == 0) {
                    drawRect(colors.tertiary.copy(alpha = 0.16f * (1f - r / 8f)), Offset(c * cell, r * cell), Size(cell, cell))
                }
            }
        }
        fun Modifier.float(x: Int, y: Int, phase: Float) = offset(x.dp, y.dp).graphicsLayer {
            translationY = 9.dp.toPx() * sin(t * 2f + phase)
            rotationZ = 5f * sin(t + phase)
            scaleX = drop.value; scaleY = drop.value
        }
        Text("♞", fontSize = 130.sp, color = colors.primary, modifier = Modifier.float(0, -10, 0f))
        Text("♜", fontSize = 48.sp, color = colors.tertiary, modifier = Modifier.float(-115, 25, 1.6f))
        Text("♛", fontSize = 56.sp, color = colors.secondary, modifier = Modifier.float(112, -35, 3.1f))
        Text("♝", fontSize = 36.sp, color = colors.primary, modifier = Modifier.float(100, 60, 4.4f).alpha(0.7f))
    }
}

@Composable
private fun BigButton(text: String, busy: Boolean, enabled: Boolean, onClick: () -> Unit) {
    val source = remember { MutableInteractionSource() }
    val pressed by source.collectIsPressedAsState()
    val scale by animateFloatAsState(if (pressed) 0.94f else 1f, spring(dampingRatio = 0.4f), label = "press")
    Button(
        onClick = onClick, enabled = enabled && !busy, interactionSource = source,
        shape = RoundedCornerShape(16.dp),
        modifier = Modifier.fillMaxWidth().height(54.dp).graphicsLayer { scaleX = scale; scaleY = scale },
    ) {
        if (busy) {
            val spin = rememberInfiniteTransition(label = "busy")
            val hop by spin.animateFloat(0f, 1f, infiniteRepeatable(tween(700, easing = LinearEasing)), label = "hop")
            Text("♞", fontSize = 26.sp, modifier = Modifier.graphicsLayer {
                translationY = -10.dp.toPx() * sin(hop * PI.toFloat())
                rotationZ = 360f * hop
            })
        } else {
            Text(text, fontSize = 16.sp)
        }
    }
}

@Composable
private fun OtpBoxes(value: String, onChange: (String) -> Unit) {
    val colors = MaterialTheme.colorScheme
    BasicTextField(
        value = value,
        onValueChange = { new -> onChange(new.filter { it.isDigit() }.take(OTP_LENGTH)) },
        keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.NumberPassword),
        decorationBox = {
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                for (i in 0 until OTP_LENGTH) {
                    val filled = i < value.length
                    val pop by animateFloatAsState(if (filled) 1.08f else 1f, spring(dampingRatio = 0.35f), label = "pop")
                    Box(
                        Modifier.weight(1f).height(56.dp).graphicsLayer { scaleX = pop; scaleY = pop }
                            .background(colors.surface, RoundedCornerShape(14.dp))
                            .border(
                                if (i == value.length) 2.dp else 1.dp,
                                if (i == value.length) colors.primary else colors.outlineVariant,
                                RoundedCornerShape(14.dp),
                            ),
                        contentAlignment = Alignment.Center,
                    ) { Text(value.getOrNull(i)?.toString() ?: "", fontSize = 22.sp, color = colors.onSurface) }
                }
            }
        },
    )
}

@Composable
private fun SuccessTick() {
    val color = MaterialTheme.colorScheme.secondary
    val p = remember { Animatable(0f) }
    LaunchedEffect(Unit) { p.animateTo(1f, tween(700)) }
    Canvas(Modifier.size(96.dp)) {
        val w = size.width
        val stroke = 7.dp.toPx()
        drawArc(color, -90f, 360f * p.value, false, style = androidx.compose.ui.graphics.drawscope.Stroke(stroke))
        val a = (p.value * 2f - 0.6f).coerceIn(0f, 1f)
        val b = (p.value * 2f - 1f).coerceIn(0f, 1f)
        val start = Offset(w * 0.28f, w * 0.52f)
        val mid = Offset(w * 0.44f, w * 0.68f)
        val end = Offset(w * 0.73f, w * 0.36f)
        if (a > 0f) drawLine(color, start, start + (mid - start) * a, stroke)
        if (b > 0f) drawLine(color, mid, mid + (end - mid) * b, stroke)
    }
}

/** Shown on the About screen. */
@Composable
fun AccountCard() {
    val ctx = LocalContext.current
    com.chessbook.app.ui.InfoCard {
        Text("Account", style = MaterialTheme.typography.titleSmall)
        Text(Account.email ?: "You are using Chess-Book as a guest.", style = MaterialTheme.typography.bodyMedium)
        OutlinedButton(onClick = { Account.leave(ctx) }) {
            Text(if (Account.email != null) "Log out" else "Log in with email")
        }
    }
}
