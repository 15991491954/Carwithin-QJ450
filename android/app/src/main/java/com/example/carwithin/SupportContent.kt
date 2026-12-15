package com.example.carwithin

import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import android.net.Uri
import androidx.compose.foundation.clickable
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.foundation.layout.*
import androidx.compose.material3.*
import androidx.compose.material3.pulltorefresh.PullToRefreshBox
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalUriHandler
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.withStyle
import androidx.compose.ui.unit.dp
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import kotlinx.coroutines.launch

private const val EMAIL = "hl8380@qq.com"
private const val SHARED_DIRECTORY = "作者旗下多个项目共用这份赞赏名单，感谢大家对开发与维护的支持。"

@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun SupportContent() {
    val context = LocalContext.current
    val uriHandler = LocalUriHandler.current
    val store = remember(context) { SupporterStore(context) }
    var directory by remember(store) { mutableStateOf<SupporterDirectory?>(null) }
    var loading by remember(store) { mutableStateOf(true) }
    var refreshing by remember { mutableStateOf(false) }
    var contact by remember { mutableStateOf(false) }
    var message by remember { mutableStateOf<String?>(null) }
    val scope = rememberCoroutineScope()

    LaunchedEffect(store) {
        directory = store.local()
        loading = false
        store.refresh()?.let { directory = it }
    }
    PullToRefreshBox(isRefreshing = refreshing, onRefresh = {
        if (!refreshing) {
            refreshing = true
            scope.launch {
                try { store.refresh()?.let { directory = it } }
                finally { refreshing = false }
            }
        }
    }, modifier = Modifier.fillMaxSize()) {
        Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(horizontal = 20.dp, vertical = 18.dp),
            verticalArrangement = Arrangement.spacedBy(22.dp)) {
            Group {
                SupportDescription("感谢每一位同行者", "一起让更多车型用上 CarPlay。感谢大家的代码、适配测试、资料与赞赏支持。")
            }
            Group("开发与测试贡献") {
                val contributors = remember(directory) {
                    (appContributors + directory?.contributors.orEmpty()).distinctBy { it.name }
                        .distinctBy { it.github?.lowercase() ?: it.name }
                }
                contributors.forEachIndexed { index, person ->
                    if (index > 0) HorizontalDivider(Modifier.padding(horizontal = 18.dp))
                    val action = person.github?.let { login ->
                        Modifier.clickable(role = Role.Button) {
                            if (runCatching { uriHandler.openUri("https://github.com/$login") }.isFailure) {
                                message = "无法打开 GitHub"
                            }
                        }
                    } ?: Modifier
                    Box(
                        action.fillMaxWidth().heightIn(min = 48.dp)
                            .padding(horizontal = 18.dp, vertical = 8.dp),
                        contentAlignment = Alignment.CenterStart,
                    ) {
                        Text(
                            buildAnnotatedString {
                                withStyle(SpanStyle(fontWeight = FontWeight.SemiBold)) { append(person.name) }
                                withStyle(SpanStyle(color = MaterialTheme.colorScheme.onSurfaceVariant)) {
                                    append(" · ")
                                    append(person.contribution)
                                }
                            },
                            style = MaterialTheme.typography.bodyMedium,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                        )
                    }
                }
            }

            Group("感谢赞赏支持", titleStyle = MaterialTheme.typography.titleMedium) {
                Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
                    val current = directory
                    when {
                        loading -> Text("正在读取名单…")
                        current == null || current.people.isEmpty() -> Text("暂无可显示的名单")
                        else -> {
                            val dark = isSystemInDarkTheme()
                            val groups = remember(current) { current.people.groupBy { it.color } }
                            SupportColor.entries.asReversed().forEach { color ->
                                groups[color]?.let { people ->
                                    val names = people.joinToString("    ") { it.name.codePoints().toArray()
                                        .joinToString("\u2060") { codePoint -> String(Character.toChars(codePoint)) } }
                                    Text(names, Modifier.clearAndSetSemantics {
                                        contentDescription = people.joinToString("，") { it.name }
                                    }, color = supporterTextColor(color, dark),
                                        style = MaterialTheme.typography.bodyMedium)
                                }
                            }
                        }
                    }
                }
            }
            SupportFooter(SHARED_DIRECTORY)
            Group {
                SupportDescription("联系作者", EMAIL, Modifier.clickable(role = Role.Button) { contact = true })
            }
            SupportFooter("名单更新于 ${directory?.updatedAt ?: "—"}。昵称有误、漏登或需要匿名、移除，可通过邮箱联系作者。")
        }
    }
    if (contact) {
        AlertDialog(onDismissRequest = { contact = false }, title = { Text("联系作者") },
            text = { Text(EMAIL) }, confirmButton = {
                TextButton(onClick = {
                    contact = false
                    if (!sendSupportEmail(context)) message = "未找到邮件应用，可以复制邮箱后手动发送。"
                }) { Text("发送邮件") }
            }, dismissButton = {
                TextButton(onClick = {
                    contact = false
                    copySupportEmail(context)
                    message = "已复制邮箱 $EMAIL"
                }) { Text("复制邮箱") }
                TextButton(onClick = { contact = false }) { Text("取消") }
            })
    }
    message?.let { SupportNotice(it) { message = null } }
}

@Composable
internal fun SupportInfo() {
    val context = LocalContext.current
    var message by remember { mutableStateOf<String?>(null) }
    Group {
        SupportDescription("每一份支持，都值得感谢", "这份名单由作者旗下多个项目共用，感谢你帮助项目持续改进。")
    }
    Group("昵称与展示") {
        SupportDescription("展示昵称", "优先使用备注昵称。未备注时，微信使用赞赏昵称，支付宝使用脱敏姓名。")
        HorizontalDivider(Modifier.padding(horizontal = 18.dp))
        SupportDescription("匿名或不上名单", "备注「匿名」隐藏昵称；备注「不上名单」不展示。也可通过邮件修改或移除。")
        HorizontalDivider(Modifier.padding(horizontal = 18.dp))
        SupportDescription("累计与颜色", "昵称颜色按累计赞赏金额区分，仅用于表达感谢，不展示具体金额。")
    }
    SupportFooter("赞赏自愿，不影响软件使用或适配安排。")
    Group("修改、补登与核对") {
        Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Text(EMAIL, fontWeight = FontWeight.SemiBold)
            Text("请说明当前昵称和修改内容。漏登、累计有误或需要合并时，可提供支付截图或订单号，并遮挡无关信息。",
                color = MaterialTheme.colorScheme.onSurfaceVariant)
            FlowRow(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                FilledTonalButton(onClick = {
                    if (!sendSupportEmail(context)) message = "未找到邮件应用，可以复制邮箱后手动发送。"
                }) { Text("发送邮件") }
                OutlinedButton(onClick = {
                    copySupportEmail(context)
                    message = "已复制邮箱 $EMAIL"
                }) { Text("复制邮箱") }
            }
        }
    }
    SupportFooter("名单定期整理；离线设备可能稍后同步。")
    message?.let { SupportNotice(it) { message = null } }
}

@Composable
private fun SupportDescription(title: String, detail: String, modifier: Modifier = Modifier) {
    Column(modifier.fillMaxWidth().padding(horizontal = 18.dp, vertical = 14.dp),
        verticalArrangement = Arrangement.spacedBy(4.dp)) {
        Text(title, style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.SemiBold)
        Text(detail, style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
    }
}

@Composable
private fun SupportFooter(text: String) {
    Text(text, Modifier.padding(horizontal = 8.dp), style = MaterialTheme.typography.bodySmall,
        color = MaterialTheme.colorScheme.onSurfaceVariant)
}

private fun sendSupportEmail(context: Context): Boolean {
    val uri = Uri.parse("mailto:$EMAIL?subject=" + Uri.encode("赞赏名单修改或核对"))
    return runCatching { context.startActivity(Intent(Intent.ACTION_SENDTO, uri)) }.isSuccess
}

private fun copySupportEmail(context: Context) {
    context.getSystemService(ClipboardManager::class.java).setPrimaryClip(ClipData.newPlainText("作者邮箱", EMAIL))
}

@Composable
private fun SupportNotice(message: String, dismiss: () -> Unit) {
    AlertDialog(onDismissRequest = dismiss, title = { Text("提示") }, text = { Text(message) },
        confirmButton = { TextButton(onClick = dismiss) { Text("完成") } })
}

@Composable
private fun supporterTextColor(color: SupportColor, dark: Boolean): Color = when (color) {
    SupportColor.STANDARD -> MaterialTheme.colorScheme.onSurface
    SupportColor.GREEN -> if (dark) Color(0xFF8EDAA7) else Color(0xFF21653E)
    SupportColor.BLUE -> MaterialTheme.colorScheme.primary
    SupportColor.PURPLE -> if (dark) Color(0xFFCDB4F6) else Color(0xFF713E9E)
    SupportColor.GOLD -> if (dark) Color(0xFFF2CD76) else Color(0xFF805800)
}
