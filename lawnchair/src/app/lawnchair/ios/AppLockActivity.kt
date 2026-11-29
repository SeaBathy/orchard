package app.lawnchair.ios

import android.content.Context
import android.content.Intent
import android.os.Bundle
import android.view.WindowManager
import androidx.activity.ComponentActivity
import androidx.activity.compose.BackHandler
import androidx.activity.compose.setContent
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.systemBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.android.launcher3.R
import kotlinx.coroutines.delay

/**
 * The PIN screen of "Locked Apps" ([IosAppLock]): asks for a PIN ([IosAppLockPins]), lets the
 * user choose a new one, or (when no PIN is set) hosts the phone's own unlock prompt over an app
 * that was opened from outside Orchard ([IosAppLockGuard]).
 *
 * "Forgot PIN?" asks for the phone's screen lock, the master, and removes the forgotten PIN.
 */
class AppLockActivity : ComponentActivity() {

    private var token = 0
    private var finished = false
    private var devicePromptShowing = false

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        // Never in screenshots or the Recents picture.
        window.addFlags(WindowManager.LayoutParams.FLAG_SECURE)
        if (savedInstanceState != null) {
            // The callbacks did not survive: nothing to answer any more.
            finish()
            return
        }
        show(intent)
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        // A newer request replaces the one on screen.
        answer(false)
        finished = false
        setIntent(intent)
        show(intent)
    }

    private fun show(intent: Intent) {
        token = intent.getIntExtra(EXTRA_TOKEN, 0)
        val packageName = intent.getStringExtra(EXTRA_PACKAGE)
        val title = intent.getStringExtra(EXTRA_TITLE).orEmpty()
        val choose = intent.getBooleanExtra(EXTRA_CHOOSE, false)
        if (requests[token] == null) {
            finish()
            return
        }
        if (!choose && !IosAppLockPins.guards(this, packageName)) {
            // No PIN: the phone's own prompt, over a plain dark screen.
            setContent { Box(Modifier.fillMaxSize().background(Color.Black)) }
            askDevice(title) { succeed() }
            return
        }
        setContent {
            BackHandler { cancel() }
            if (choose) {
                ChoosePin(title = title, onCancel = ::cancel) { pin ->
                    IosAppLockPins.set(this, packageName, pin)
                    succeed()
                }
            } else {
                EnterPin(
                    title = title,
                    length = IosAppLockPins.length(this, packageName),
                    canForget = IosAppLock.deviceLockAvailable(this),
                    waitMillis = { IosAppLockPins.waitMillis(this) },
                    check = { IosAppLockPins.check(this, packageName, it) },
                    onForgot = {
                        askDevice(title) {
                            IosAppLockPins.clearGuarding(this, packageName)
                            succeed()
                        }
                    },
                    onCancel = ::cancel,
                    onSuccess = ::succeed,
                )
            }
        }
    }

    private fun askDevice(title: String, onSuccess: () -> Unit) {
        devicePromptShowing = true
        IosAppLock.askDevice(
            this,
            title,
            onCancel = {
                devicePromptShowing = false
                // Without a PIN screen behind it there is nothing to go back to.
                if (!IosAppLockPins.guards(this, intent.getStringExtra(EXTRA_PACKAGE))) cancel()
            },
        ) {
            devicePromptShowing = false
            onSuccess()
        }
    }

    private fun succeed() = answer(true).also { finish() }

    private fun cancel() = answer(false).also { finish() }

    private fun answer(success: Boolean) {
        if (finished) return
        finished = true
        val request = requests.remove(token) ?: return
        if (success) request.onSuccess() else request.onCancel()
    }

    override fun onStop() {
        super.onStop()
        // Left without an answer (Home, another app): that is a cancel, the app stays locked.
        if (!finished && !devicePromptShowing && !isChangingConfigurations) cancel()
    }

    override fun onDestroy() {
        if (!isChangingConfigurations) answer(false)
        super.onDestroy()
    }

    private class Request(val onSuccess: () -> Unit, val onCancel: () -> Unit)

    companion object {
        private const val EXTRA_TOKEN = "token"
        private const val EXTRA_PACKAGE = "package"
        private const val EXTRA_TITLE = "title"
        private const val EXTRA_CHOOSE = "choose"

        private val requests = HashMap<Int, Request>()
        private var nextToken = 1

        /** Asks for the PIN of [packageName] (null: Orchard's own pages), or the phone's lock if none is set. */
        @JvmStatic
        fun ask(context: Context, packageName: String?, title: String, onCancel: () -> Unit, onSuccess: () -> Unit) =
            start(context, packageName, title, false, onCancel, onSuccess)

        /** Lets the user choose a new PIN for [packageName] (null: the Orchard PIN). */
        @JvmStatic
        fun choose(context: Context, packageName: String?, title: String, onDone: () -> Unit) =
            start(context, packageName, title, true, {}, onDone)

        private fun start(
            context: Context,
            packageName: String?,
            title: String,
            choose: Boolean,
            onCancel: () -> Unit,
            onSuccess: () -> Unit,
        ) {
            val token = nextToken++
            requests[token] = Request(onSuccess, onCancel)
            val intent = Intent(context, AppLockActivity::class.java)
                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_NO_ANIMATION)
                .putExtra(EXTRA_TOKEN, token)
                .putExtra(EXTRA_PACKAGE, packageName)
                .putExtra(EXTRA_TITLE, title)
                .putExtra(EXTRA_CHOOSE, choose)
            runCatching { context.startActivity(intent) }.onFailure {
                requests.remove(token)
                onCancel()
            }
        }
    }
}

private val PadKey = 76.dp
private val PadGap = 22.dp
private val Dim = Color(0x33FFFFFF)

@Composable
private fun EnterPin(
    title: String,
    length: Int,
    canForget: Boolean,
    waitMillis: () -> Long,
    check: (String) -> Boolean,
    onForgot: () -> Unit,
    onCancel: () -> Unit,
    onSuccess: () -> Unit,
) {
    var entered by remember { mutableStateOf("") }
    var wrong by remember { mutableIntStateOf(0) }
    var wait by remember { mutableLongStateOf(waitMillis()) }
    LaunchedEffect(wrong) {
        wait = waitMillis()
        while (wait > 0L) {
            delay(500)
            wait = waitMillis()
        }
    }
    val note = when {
        wait > 0L -> stringResource(R.string.ios_app_lock_pin_wait, ((wait + 999) / 1000).toInt())
        wrong > 0 -> stringResource(R.string.ios_app_lock_pin_wrong)
        else -> ""
    }
    PinScaffold(
        title = title,
        note = note,
        filled = entered.length,
        total = length,
        left = if (canForget) stringResource(R.string.ios_app_lock_pin_forgot) else null,
        onLeft = onForgot,
        right = stringResource(if (entered.isEmpty()) android.R.string.cancel else R.string.ios_app_lock_pin_delete),
        onRight = { if (entered.isEmpty()) onCancel() else entered = entered.dropLast(1) },
        onDigit = { digit ->
            if (wait <= 0L && entered.length < length) {
                entered += digit
                if (entered.length == length) {
                    if (check(entered)) {
                        onSuccess()
                    } else {
                        entered = ""
                        wrong++
                    }
                }
            }
        },
    )
}

@Composable
private fun ChoosePin(title: String, onCancel: () -> Unit, onChosen: (String) -> Unit) {
    var first by remember { mutableStateOf<String?>(null) }
    var entered by remember { mutableStateOf("") }
    var mismatch by remember { mutableStateOf(false) }
    val enough = entered.length >= IosAppLockPins.MIN_LENGTH
    PinScaffold(
        title = title,
        note = when {
            first != null -> stringResource(R.string.ios_app_lock_pin_again)
            mismatch -> stringResource(R.string.ios_app_lock_pin_mismatch)
            else -> stringResource(R.string.ios_app_lock_pin_new)
        },
        filled = entered.length,
        total = maxOf(entered.length, first?.length ?: IosAppLockPins.MIN_LENGTH),
        left = if (enough) stringResource(R.string.ios_app_lock_pin_next) else null,
        onLeft = {
            val chosen = first
            if (chosen == null) {
                first = entered
                entered = ""
                mismatch = false
            } else if (chosen == entered) {
                onChosen(entered)
            } else {
                first = null
                entered = ""
                mismatch = true
            }
        },
        right = stringResource(if (entered.isEmpty()) android.R.string.cancel else R.string.ios_app_lock_pin_delete),
        onRight = { if (entered.isEmpty()) onCancel() else entered = entered.dropLast(1) },
        onDigit = { digit -> if (entered.length < IosAppLockPins.MAX_LENGTH) entered += digit },
    )
}

@Composable
private fun PinScaffold(
    title: String,
    note: String,
    filled: Int,
    total: Int,
    left: String?,
    onLeft: () -> Unit,
    right: String,
    onRight: () -> Unit,
    onDigit: (Char) -> Unit,
) {
    Column(
        modifier = Modifier
            .fillMaxSize()
            .background(Color.Black)
            .systemBarsPadding()
            .padding(horizontal = 24.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.Center,
    ) {
        Text(text = title, color = Color.White, fontSize = 20.sp, textAlign = TextAlign.Center)
        Spacer(Modifier.height(22.dp))
        Row(horizontalArrangement = Arrangement.spacedBy(18.dp)) {
            repeat(total) { index ->
                Box(
                    Modifier
                        .size(13.dp)
                        .clip(CircleShape)
                        .then(
                            if (index < filled) {
                                Modifier.background(Color.White)
                            } else {
                                Modifier.border(1.2.dp, Color.White, CircleShape)
                            },
                        ),
                )
            }
        }
        Box(Modifier.height(52.dp), contentAlignment = Alignment.Center) {
            Text(text = note, color = Color(0xB3FFFFFF), fontSize = 14.sp, textAlign = TextAlign.Center)
        }
        Column(verticalArrangement = Arrangement.spacedBy(16.dp)) {
            listOf("123", "456", "789").forEach { row ->
                Row(horizontalArrangement = Arrangement.spacedBy(PadGap)) {
                    row.forEach { digit -> DigitKey(digit) { onDigit(digit) } }
                }
            }
            Row(horizontalArrangement = Arrangement.spacedBy(PadGap), verticalAlignment = Alignment.CenterVertically) {
                TextKey(left, onLeft)
                DigitKey('0') { onDigit('0') }
                TextKey(right, onRight)
            }
        }
    }
}

@Composable
private fun DigitKey(digit: Char, onClick: () -> Unit) {
    Box(
        modifier = Modifier
            .size(PadKey)
            .clip(CircleShape)
            .background(Dim)
            .clickable(role = Role.Button, onClick = onClick),
        contentAlignment = Alignment.Center,
    ) {
        Text(text = digit.toString(), color = Color.White, fontSize = 32.sp, fontWeight = FontWeight.Light)
    }
}

@Composable
private fun TextKey(label: String?, onClick: () -> Unit) {
    Box(
        modifier = Modifier
            .width(PadKey)
            .height(PadKey)
            .then(if (label != null) Modifier.clip(CircleShape).clickable(role = Role.Button, onClick = onClick) else Modifier),
        contentAlignment = Alignment.Center,
    ) {
        if (label != null) {
            Text(text = label, color = Color.White, fontSize = 14.sp, textAlign = TextAlign.Center, maxLines = 2)
        }
    }
}
