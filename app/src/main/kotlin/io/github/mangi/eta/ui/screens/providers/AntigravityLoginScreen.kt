package io.github.mangi.eta.ui.screens.providers

import android.content.ActivityNotFoundException
import android.content.Intent
import android.net.Uri
import android.widget.Toast
import androidx.compose.foundation.layout.padding
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.LifecycleResumeEffect
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import io.github.mangi.eta.R
import io.github.mangi.eta.agent.auth.AntigravityLoginOutput
import io.github.mangi.eta.agent.terminal.LinuxDistribution
import io.github.mangi.eta.agent.terminal.LinuxExecutionBackend
import io.github.mangi.eta.agent.terminal.TerminalEnvironment
import io.github.mangi.eta.agent.terminal.TerminalRuntime
import io.github.mangi.eta.agent.terminal.shellQuote
import io.github.mangi.eta.agent.terminal.linux.LinuxEnvironmentPaths
import io.github.mangi.eta.agent.terminal.ptySupported
import io.github.mangi.eta.ui.components.ScaffoldPage
import io.github.mangi.eta.ui.screens.terminal.ConsoleScreen
import io.github.mangi.eta.ui.state.ConsoleStore
import io.github.mangi.eta.ui.state.UserTerminalStore
import kotlinx.coroutines.flow.MutableStateFlow
import top.yukonga.miuix.kmp.basic.Card
import top.yukonga.miuix.kmp.preference.ArrowPreference

@Composable
internal fun AntigravityLoginScreen(
    terminalStore: UserTerminalStore,
    onOpenLinux: () -> Unit,
    onBack: () -> Unit,
) {
    val context = LocalContext.current
    val rootfs = remember(context) {
        LinuxEnvironmentPaths.rootfsDir(context, LinuxDistribution.DEBIAN, LinuxExecutionBackend.PROOT)
    }
    val ready = remember(rootfs) { MutableStateFlow(LinuxEnvironmentPaths.rootfsReady(rootfs.absolutePath)) }
    LifecycleResumeEffect(rootfs) {
        ready.value = LinuxEnvironmentPaths.rootfsReady(rootfs.absolutePath)
        onPauseOrDispose {}
    }
    val linuxReady by ready.collectAsStateWithLifecycle()
    val supported = remember { ptySupported() }
    val nativeAgy = remember { TerminalRuntime.nativeExecutable("libagy_exec.so") }
    if ((!linuxReady && nativeAgy == null) || !supported) {
        ScaffoldPage(title = stringResource(R.string.antigravity_login_title), onBack = onBack) {
            item {
                Card(modifier = Modifier.padding(horizontal = 12.dp, vertical = 8.dp)) {
                    ArrowPreference(
                        title = stringResource(R.string.antigravity_login_linux),
                        summary = stringResource(R.string.antigravity_login_linux_note),
                        onClick = onOpenLinux,
                    )
                }
            }
        }
        return
    }

    val scope = rememberCoroutineScope()
    val output = remember { AntigravityLoginOutput() }
    val environment = if (nativeAgy == null) TerminalEnvironment.DEBIAN else TerminalEnvironment.ANDROID
    val store = remember(rootfs, scope, output, environment) {
        ConsoleStore(
            context,
            scope,
            linuxRootfsFor = { rootfs.absolutePath },
            onConsoleOutput = output::append,
            useAndroidAppIdentity = nativeAgy != null,
        ).apply { switchEnvironment(environment) }
    }
    DisposableEffect(store) { onDispose { store.close() } }
    val state by store.uiState.collectAsStateWithLifecycle()
    val url by output.authorizationUrl.collectAsStateWithLifecycle()
    var openedUrl by remember { mutableStateOf<String?>(null) }
    fun openAuthorization(authorizationUrl: String) {
        val intent = Intent(Intent.ACTION_VIEW, Uri.parse(authorizationUrl))
            .addCategory(Intent.CATEGORY_BROWSABLE)
        // The same request repeatedly showed Google's source warning in Edge on Android.
        // Chrome continued to Google's account chooser without changing the default browser.
        for (browserIntent in listOf(Intent(intent).setPackage("com.android.chrome"), intent)) {
            try {
                context.startActivity(browserIntent)
                return
            } catch (_: ActivityNotFoundException) {
                continue
            } catch (_: SecurityException) {
                continue
            }
        }
        Toast.makeText(context, R.string.antigravity_login_browser_unavailable, Toast.LENGTH_SHORT).show()
    }
    LaunchedEffect(url) {
        val authorizationUrl = url ?: return@LaunchedEffect
        if (authorizationUrl != openedUrl) {
            openedUrl = authorizationUrl
            openAuthorization(authorizationUrl)
        }
    }
    LaunchedEffect(state.connected, state.activeSessionId) {
        if (state.connected && state.activeSessionId != null) {
            output.reset()
            val command = nativeAgy?.let {
                "cd && SSH_CONNECTION='127.0.0.1 1 127.0.0.1 22' " +
                    "${shellQuote(it.absolutePath)} acp --login"
            } ?: ANTIGRAVITY_LOGIN_COMMAND
            store.write(command + "\r")
        }
    }
    ConsoleScreen(
        store = store,
        terminalStore = terminalStore,
        onExitConsole = onBack,
        onOpenEnvironment = onOpenLinux,
        header = {
            Card(modifier = Modifier.padding(horizontal = 12.dp, vertical = 6.dp)) {
                ArrowPreference(
                    title = stringResource(R.string.antigravity_login_title),
                    summary = stringResource(
                        if (nativeAgy == null) R.string.antigravity_login_instructions
                        else R.string.antigravity_native_login_instructions,
                    ),
                    onClick = onBack,
                )
                url?.let { authorizationUrl ->
                    ArrowPreference(
                        title = stringResource(R.string.antigravity_login_open_browser),
                        onClick = { openAuthorization(authorizationUrl) },
                    )
                }
            }
        },
    )
}

private val ANTIGRAVITY_LOGIN_COMMAND = """
    cd && (
        export PATH="${'$'}HOME/.local/bin:${'$'}PATH"
        if ! command -v agy >/dev/null 2>&1; then
            installer=${'$'}(mktemp) || exit 1
            trap 'rm -f "${'$'}installer"' EXIT
            curl -fsSL https://antigravity.google/cli/install.sh -o "${'$'}installer" &&
                bash "${'$'}installer" || exit 1
        fi
        env SSH_CONNECTION="127.0.0.1 1 127.0.0.1 22" agy acp --login
    )
""".trimIndent()
