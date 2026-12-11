package com.kaivoflow.app

import android.content.Intent
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.slideInHorizontally
import androidx.compose.animation.slideOutHorizontally
import androidx.compose.material3.Surface
import androidx.compose.runtime.Composable
import androidx.compose.ui.platform.LocalContext
import androidx.navigation.NavHostController
import androidx.navigation.NavType
import androidx.navigation.compose.NavHost
import androidx.navigation.compose.composable
import androidx.navigation.compose.rememberNavController
import androidx.navigation.navArgument
import androidx.hilt.navigation.compose.hiltViewModel
import com.kaivoflow.core.design.KaivoTheme
import com.kaivoflow.feature.canvas.CanvasScreen
import com.kaivoflow.feature.flows.FlowListScreen
import com.kaivoflow.feature.flows.PublishSheetEntry
import com.kaivoflow.feature.flows.RunHistoryScreen
import com.kaivoflow.feature.flows.ai.AiAssistantScreen
import com.kaivoflow.feature.permissions.KaivoPermission
import com.kaivoflow.feature.permissions.PermissionCentreScreen
import com.kaivoflow.feature.settings.CredentialsScreen
import com.kaivoflow.feature.settings.PrivacyCentreScreen
import com.kaivoflow.feature.settings.ReliabilityCenterScreen
import com.kaivoflow.feature.settings.SettingsScreen
import com.kaivoflow.core.nodes.TriggerSpecs
import com.kaivoflow.core.work.FlowScheduler
import dagger.hilt.android.AndroidEntryPoint
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch
import javax.inject.Inject

/**
 * The only Activity. Everything below is Compose.
 *
 * `MainActivity` also owns the share-sheet hand-off: text shared into KaivoFlow becomes the seed
 * item of a Share Spark Run, which is why the entry point is `singleTask`.
 */
@AndroidEntryPoint
class MainActivity : ComponentActivity() {

    @Inject lateinit var scheduler: FlowScheduler
    @Inject lateinit var approvals: com.kaivoflow.core.ai.ApprovalRelay

    private val dispatchScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)

    /** A page to open in the browser (from a home-screen shortcut the browser created). */
    private val browserLink = androidx.compose.runtime.mutableStateOf<String?>(null)

    override fun onCreate(savedInstanceState: Bundle?) {
        enableEdgeToEdge()
        super.onCreate(savedInstanceState)
        handleShare(intent)
        handleBrowserLink(intent)
        setContent {
            KaivoTheme {
                Surface(color = KaivoTheme.colors.canvasVoid) {
                    KaivoNavHost(browserLink = browserLink.value, onBrowserLinkHandled = { browserLink.value = null })
                    // Approve/deny for agent tools that start outside a chat (Test Step, hand-started Run).
                    com.kaivoflow.feature.flows.ai.ApprovalDialogHost(approvals)
                }
            }
        }
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        handleShare(intent)
        handleBrowserLink(intent)
    }

    private fun handleBrowserLink(intent: Intent?) {
        val url = intent?.getStringExtra(com.kaivoflow.feature.browser.BrowserLinks.EXTRA_URL) ?: return
        if (url.startsWith("http")) browserLink.value = url
    }

    /** "Share to KaivoFlow" becomes the seed item of every enabled Share Spark. */
    private fun handleShare(intent: Intent?) {
        if (intent?.action != Intent.ACTION_SEND) return
        val text = intent.getStringExtra(Intent.EXTRA_TEXT) ?: return
        val subject = intent.getStringExtra(Intent.EXTRA_SUBJECT).orEmpty()
        dispatchScope.launch {
            runCatching {
                scheduler.dispatchTrigger(
                    TriggerSpecs.SHARE,
                    mapOf("text" to text.take(4_000), "subject" to subject, "sharedAt" to System.currentTimeMillis()),
                )
            }
        }
    }
}

private object Routes {
    /** The hub: FlowForge, Browser and RPA studio. */
    const val Hub = "hub"
    /** FlowForge, the visual workflow platform (the original home screen). */
    const val Flows = "flows"
    const val Canvas = "canvas/{flowId}"
    const val History = "history"
    const val Settings = "settings?tab={tab}"
    fun settings(tab: String? = null) = if (tab == null) "settings" else "settings?tab=$tab"
    const val Browser = "browser?url={url}"
    fun browser(url: String? = null) = if (url == null) "browser" else "browser?url=" + android.net.Uri.encode(url)
    const val Reliability = "reliability"
    const val Privacy = "privacy"
    const val Permissions = "permissions"
    const val Credentials = "credentials"
    const val Assistant = "assistant?flowId={flowId}&prompt={prompt}"
    const val AgentBuilder = "agent_builder?agentId={agentId}"

    fun canvas(flowId: String) = "canvas/$flowId"
    const val Monitor = "monitor/{kind}/{id}"
    fun monitor(kind: String, id: String) = "monitor/$kind/$id"
    fun assistant(flowId: String? = null, prompt: String? = null): String {
        val args = buildList {
            if (flowId != null) add("flowId=$flowId")
            // A prepared request (the canvas "Fix with AI"); Ask AI puts it in the box, the person sends it.
            if (!prompt.isNullOrBlank()) add("prompt=" + android.net.Uri.encode(prompt))
        }
        return if (args.isEmpty()) "assistant" else "assistant?" + args.joinToString("&")
    }
    fun agentBuilder(agentId: String? = null) = if (agentId != null) "agent_builder?agentId=$agentId" else "agent_builder"
}

@Composable
private fun KaivoNavHost(
    sharedText: String? = null,
    browserLink: String? = null,
    onBrowserLinkHandled: () -> Unit = {},
    navController: NavHostController = rememberNavController(),
) {
    androidx.compose.runtime.LaunchedEffect(browserLink) {
        if (browserLink != null) {
            navController.navigate(Routes.browser(browserLink)) { launchSingleTop = true }
            onBrowserLinkHandled()
        }
    }
    val motion = KaivoTheme.motion
    val duration = if (motion.reduceMotion) 0 else 260

    NavHost(
        navController = navController,
        startDestination = Routes.Hub,
        enterTransition = { slideInHorizontally(tween(duration)) { it / 6 } + fadeIn(tween(duration)) },
        exitTransition = { fadeOut(tween(duration)) },
        popEnterTransition = { fadeIn(tween(duration)) },
        popExitTransition = { slideOutHorizontally(tween(duration)) { it / 6 } + fadeOut(tween(duration)) },
    ) {
        composable(Routes.Hub) {
            com.kaivoflow.app.hub.HubScreen(
                onOpenForge = { navController.navigate(Routes.Flows) { launchSingleTop = true } },
                onOpenBrowser = { navController.navigate(Routes.browser()) { launchSingleTop = true } },
                onOpenRpa = { navController.navigate(com.kaivoflow.feature.rpa.RpaRoutes.Home) { launchSingleTop = true } },
                onOpenSettings = { navController.navigate(Routes.settings()) },
            )
        }
        composable(Routes.Flows) {
            FlowListScreen(
                onBack = { navController.popBackStack() },
                onOpenFlow = { flowId -> navController.navigate(Routes.canvas(flowId)) },
                onOpenHistory = { navController.navigate(Routes.History) },
                onOpenSettings = { navController.navigate(Routes.settings()) },
                onOpenPrompt = { flowId -> navController.navigate(Routes.canvas(flowId)) },
                onOpenAiAssistant = { flowId -> navController.navigate(Routes.assistant(flowId)) },
                onOpenAgentBuilder = { agentId -> navController.navigate(Routes.agentBuilder(agentId)) },
                onOpenMonitor = { kind, id -> navController.navigate(Routes.monitor(kind, id)) },
            )
        }
        composable(Routes.History) {
            RunHistoryScreen(onBack = { navController.popBackStack() })
        }
        composable(
            route = Routes.Canvas,
            arguments = listOf(navArgument("flowId") { type = NavType.StringType }),
        ) {
            CanvasScreen(
                onBack = { navController.popBackStack() },
                onOpenRunHistory = { navController.navigate(Routes.History) },
                onOpenCredentials = { navController.navigate(Routes.Credentials) },
                onOpenAiAssistant = { flowId -> navController.navigate(Routes.assistant(flowId)) },
                onFixWithAi = { flowId, prompt -> navController.navigate(Routes.assistant(flowId, prompt)) },
                onOpenMonitor = { flowId -> navController.navigate(Routes.monitor("flow", flowId)) },
                publishEntry = { flowId, onDismiss, onFix -> PublishSheetEntry(flowId, onDismiss, onFix) },
            )
        }
        composable(
            route = Routes.Assistant,
            arguments = listOf(
                navArgument("flowId") {
                    type = NavType.StringType
                    nullable = true
                    defaultValue = null
                },
                navArgument("prompt") {
                    type = NavType.StringType
                    nullable = true
                    defaultValue = null
                },
            ),
        ) {
            AiAssistantScreen(
                onBack = { navController.popBackStack() },
                onOpenCanvas = { flowId ->
                    navController.navigate(Routes.canvas(flowId)) {
                        popUpTo(Routes.Flows)
                    }
                },
            )
        }
        composable(
            route = Routes.AgentBuilder,
            arguments = listOf(
                navArgument("agentId") {
                    type = NavType.StringType
                    nullable = true
                    defaultValue = null
                }
            ),
        ) {
            val builderViewModel: com.kaivoflow.feature.flows.ai.agent.AgentBuilderViewModel = hiltViewModel()
            com.kaivoflow.feature.flows.ai.agent.AgentBuilderScreen(
                viewModel = builderViewModel,
                onNavigateBack = { navController.popBackStack() },
                onAskAi = { prompt -> navController.navigate(Routes.assistant(null, prompt)) },
                onOpenMonitor = { agentId -> navController.navigate(Routes.monitor("agent", agentId)) },
            )
        }
        composable(
            route = Routes.Browser,
            arguments = listOf(navArgument("url") { type = NavType.StringType; nullable = true; defaultValue = null }),
        ) { entry ->
            com.kaivoflow.feature.browser.BrowserScreen(
                onExit = { navController.popBackStack() },
                onOpenSettings = { navController.navigate(Routes.settings("browser")) { launchSingleTop = true } },
                initialUrl = entry.arguments?.getString("url"),
            )
        }
        // The RPA studio: its own screens, own storage, own engine.
        composable(com.kaivoflow.feature.rpa.RpaRoutes.Home) {
            com.kaivoflow.feature.rpa.home.RpaHomeScreen(
                onBack = { navController.popBackStack() },
                onOpen = { id, run -> navController.navigate(com.kaivoflow.feature.rpa.RpaRoutes.designer(id, run)) },
                onRecord = { id -> navController.navigate(com.kaivoflow.feature.rpa.RpaRoutes.designer(id, record = true)) },
            )
        }
        composable(
            route = com.kaivoflow.feature.rpa.RpaRoutes.Designer,
            arguments = listOf(
                navArgument("flowId") { type = NavType.StringType },
                navArgument("run") { type = NavType.BoolType; defaultValue = false },
                navArgument("record") { type = NavType.BoolType; defaultValue = false },
            ),
        ) { entry ->
            com.kaivoflow.feature.rpa.designer.RpaDesignerScreen(
                onBack = { navController.popBackStack() },
                autoRun = entry.arguments?.getBoolean("run") == true,
                autoRecord = entry.arguments?.getBoolean("record") == true,
            )
        }
        composable(
            route = Routes.Settings,
            arguments = listOf(navArgument("tab") { type = NavType.StringType; nullable = true; defaultValue = null }),
        ) { entry ->
            val context = LocalContext.current
            SettingsScreen(
                initialTab = entry.arguments?.getString("tab"),
                browserSettingsPane = { com.kaivoflow.feature.browser.settings.BrowserSettingsPane() },
                onBack = { navController.popBackStack() },
                onOpenPrivacy = { navController.navigate(Routes.Privacy) },
                onOpenPermissions = { navController.navigate(Routes.Permissions) },
                onOpenCredentials = { navController.navigate(Routes.Credentials) },
                onOpenHistory = { navController.navigate(Routes.History) },
                onOpenReliability = { navController.navigate(Routes.Reliability) },
                onRequestPermission = { permission -> request(context, permission) },
                onOpenAppSettings = { openAppSettings(context) },
            )
        }
        composable(
            route = Routes.Monitor,
            arguments = listOf(navArgument("kind") { type = NavType.StringType }, navArgument("id") { type = NavType.StringType }),
        ) {
            com.kaivoflow.feature.flows.monitor.MonitorScreen(
                onBack = { navController.popBackStack() },
                onOpenTarget = { kind, id ->
                    navController.navigate(if (kind == "agent") Routes.agentBuilder(id) else Routes.canvas(id))
                },
            )
        }
        composable(Routes.Reliability) {
            ReliabilityCenterScreen(
                onBack = { navController.popBackStack() },
                onOpenFlow = { flowId -> navController.navigate(Routes.monitor("flow", flowId)) },
            )
        }
        composable(Routes.Privacy) {
            PrivacyCentreScreen(onBack = { navController.popBackStack() })
        }
        composable(Routes.Permissions) {
            val context = LocalContext.current
            PermissionCentreScreen(
                onBack = { navController.popBackStack() },
                onRequest = { permission -> request(context, permission) },
            )
        }
        composable(Routes.Credentials) {
            CredentialsScreen(onBack = { navController.popBackStack() })
        }
    }
}

/**
 * Routes a permission request to the right surface:
 * runtime permissions go through `ActivityResultContracts`, notification access and exact alarms go
 * to the matching Settings screen (there is no dialog for them, and pretending otherwise is a bug).
 */
private fun request(context: android.content.Context, permission: KaivoPermission) {
    val activity = context.findActivity()
    when (permission) {
        KaivoPermission.NotificationAccess ->
            context.startActivity(
                Intent(android.provider.Settings.ACTION_NOTIFICATION_LISTENER_SETTINGS)
                    .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            )
        KaivoPermission.ExactAlarms ->
            runCatching {
                context.startActivity(
                    Intent(android.provider.Settings.ACTION_REQUEST_SCHEDULE_EXACT_ALARM)
                        .setData(android.net.Uri.parse("package:${context.packageName}"))
                        .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                )
            }.onFailure {
                context.startActivity(
                    Intent(android.provider.Settings.ACTION_APPLICATION_DETAILS_SETTINGS)
                        .setData(android.net.Uri.parse("package:${context.packageName}"))
                        .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                )
            }
        KaivoPermission.IgnoreBatteryOptimizations ->
            runCatching {
                context.startActivity(
                    Intent(android.provider.Settings.ACTION_REQUEST_IGNORE_BATTERY_OPTIMIZATIONS)
                        .setData(android.net.Uri.parse("package:${context.packageName}"))
                        .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                )
            }.onFailure { openAppSettings(context) }
        // Android asks for background location on its own screen, after foreground location.
        KaivoPermission.BackgroundLocation -> openAppSettings(context)
        KaivoPermission.UsageAccess ->
            openSpecial(context, android.provider.Settings.ACTION_USAGE_ACCESS_SETTINGS, withPackage = true)
        KaivoPermission.ModifySettings ->
            openSpecial(context, android.provider.Settings.ACTION_MANAGE_WRITE_SETTINGS, withPackage = true)
        KaivoPermission.DndAccess ->
            openSpecial(context, android.provider.Settings.ACTION_NOTIFICATION_POLICY_ACCESS_SETTINGS, withPackage = false)
        else -> {
            val asks = permission.runtimePermissions
            if (asks.isNotEmpty() && activity != null) {
                activity.requestPermissions(asks.toTypedArray(), 4_101)
            }
        }
    }
}

/**
 * Opens one of Android's special-access screens. Some phones reject the package-scoped form, so it falls back to the
 * plain list, then to the app's own settings page.
 */
private fun openSpecial(context: android.content.Context, action: String, withPackage: Boolean) {
    val pkg = android.net.Uri.parse("package:${context.packageName}")
    val tries = buildList {
        if (withPackage) add(Intent(action).setData(pkg))
        add(Intent(action))
    }
    val opened = tries.any { intent ->
        runCatching { context.startActivity(intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)) }.isSuccess
    }
    if (!opened) openAppSettings(context)
}

internal fun openAppSettings(context: android.content.Context) {
    context.startActivity(
        Intent(android.provider.Settings.ACTION_APPLICATION_DETAILS_SETTINGS)
            .setData(android.net.Uri.parse("package:${context.packageName}"))
            .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
    )
}

private fun android.content.Context.findActivity(): android.app.Activity? {
    var current = this
    while (current is android.content.ContextWrapper) {
        if (current is android.app.Activity) return current
        current = current.baseContext
    }
    return null
}
