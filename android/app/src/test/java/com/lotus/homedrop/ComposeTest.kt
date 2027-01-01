package com.lotus.homedrop

import android.net.Uri
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.*
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createComposeRule
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], qualifiers = "w360dp-h800dp")
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class ComposeTest : TestPreferences() {
    @get:Rule val ui = createComposeRule()

    // Rendering-only fixture. Production authorization is still exclusively verified via devices/me.
    private fun HomeDropState.renderAuthorized() {
        val field=HomeDropState::class.java.getDeclaredField("identityState\$delegate")
        field.isAccessible=true
        @Suppress("UNCHECKED_CAST")
        (field.get(this) as MutableState<IdentityState>).value=IdentityState.AUTHORIZED
        connected=true
    }

    @Test
    fun categoriesAreIndividuallyVisibleAndClickable() {
        var index by mutableIntStateOf(0)
        ui.setContent { MaterialTheme { Categories(index) { index = it } } }
        listOf("全部", "普通文件", "应用文件", "Server 备份").forEachIndexed { i, name ->
            ui.onNodeWithText(name).assertIsDisplayed().performClick()
            ui.runOnIdle { check(index == i) }
        }
    }

    @Test
    fun navigationNoSimulatedIdentity() {
        ui.setContent {
            val c = LocalContext.current
            val scope = rememberCoroutineScope()
            val s = remember {
                HomeDropState(c.applicationContext, scope, mutableStateListOf<IncomingShare>())
            }
            MaterialTheme { Dashboard(s) }
        }
        ui.onNodeWithText("未注册").assertExists()
        ui.onNodeWithText("传输").performClick()
        ui.onNodeWithText("发送文件").assertDoesNotExist()
        ui.onNodeWithText("设置").performClick()
        ui.onNodeWithText("注册").assertExists()
        // Only bound applications appear dynamically; backup stays visibly locked.
        ui.onAllNodesWithText("锁定").assertCountEquals(1)
        ui.onNodeWithText("Checklist 单据").assertDoesNotExist()
    }

    @Test
    fun noSelectionNoSend() {
        ui.setContent {
            val c = LocalContext.current
            val scope = rememberCoroutineScope()
            val s = remember {
                HomeDropState(c.applicationContext, scope, mutableStateListOf<IncomingShare>())
                    .apply {
                        myId = "local"
                        token = "test"
                        renderAuthorized()
                        devices =
                            listOf(
                                RegisteredDevice(
                                    "other",
                                    "Peer",
                                    "windows",
                                    true,
                                    false,
                                    null,
                                    true,
                                )
                            )
                    }
            }
            MaterialTheme { Dashboard(s) }
        }
        ui.onNodeWithText("发送文件").performClick()
        ui.onNodeWithText("选择文件").assertExists()
        ui.onNodeWithText("开始发送").assertIsNotEnabled()
        ui.onNodeWithText("取消").performClick()
        ui.onNodeWithText("选择文件").assertDoesNotExist()
    }

    @Test
    fun pendingIndicatorFailureAndRetryAreIndependentOfIncoming() {
        var pending by mutableStateOf<Boolean?>(true)
        var failed by mutableStateOf<Boolean?>(null)
        var linked by mutableStateOf(false)
        var next: Boolean? = null
        ui.setContent {
            MaterialTheme {
                LinkAction(
                    RegisteredDevice("other", "Peer", "windows", true, false, null, linked, true),
                    pending,
                    failed,
                    true,
                ) {
                    next = it
                }
            }
        }
        ui.onNodeWithText("正在建立…").assertIsNotEnabled()
        ui.runOnIdle {
            pending = null
            failed = true
        }
        ui.onNodeWithText("重试建立发送链接").performClick()
        ui.runOnIdle {
            check(next == true)
            failed = null
            linked = true
        }
        ui.onNodeWithText("解除发送链接").performClick()
        ui.runOnIdle {
            check(next == false)
            linked = false
        }
        ui.onNodeWithText("建立发送链接").assertIsEnabled()
    }

    @Test
    fun mergedFiltersAndNoFalseReceipt() {
        ui.setContent {
            val c = LocalContext.current
            val scope = rememberCoroutineScope()
            val s = remember {
                HomeDropState(c.applicationContext, scope, mutableStateListOf<IncomingShare>())
                    .apply {
                        uploads.add(
                            UploadItem(Uri.EMPTY, "Holiday.png", 42).apply {
                                kind = "waiting"
                                downloaded = true
                                downloadedVia = "web"
                            }
                        )
                        uploads.add(
                            UploadItem(Uri.EMPTY, "Manual.pdf", 512).apply {
                                kind = "delivered"
                                target = "web"
                            }
                        )
                        receivedItems =
                            listOf(
                                ReceivedItem(
                                    "abc",
                                    "Notes.txt",
                                    32,
                                    "Office",
                                    "done",
                                    32,
                                    "Notes.txt",
                                    null,
                                    1000L,
                                )
                            )
                    }
            }
            MaterialTheme { Dashboard(s) }
        }
        ui.onNodeWithText("传输").performClick()
        ui.onNodeWithText("文件记录与筛选").assertDoesNotExist()
        ui.onNodeWithText("全部记录").assertExists()
        ui.onNodeWithText("待接收：").assertExists()
        ui.onNodeWithText("对方已接受：").assertDoesNotExist()
        ui.onNodeWithText("网页已取件：").assertExists()
        ui.onNodeWithText("接收记录").performClick()
        ui.onNodeWithText("本机已接收：").assertExists()
        ui.onNodeWithText("Holiday.png").assertDoesNotExist()
        ui.onNodeWithText("发送记录").performClick()
        ui.onNode(hasSetTextAction()).performTextInput("png")
        ui.onNodeWithText("Holiday.png").assertExists()
        ui.onNodeWithText("Manual.pdf").assertDoesNotExist()
        ui.onNodeWithText("筛选 ⌄").performClick()
        ui.onNodeWithText("清除筛选").performClick()
        ui.onNodeWithText("Manual.pdf").assertExists()
        ui.onNodeWithText("管理").performScrollTo().performClick()
        ui.onNodeWithText("清空本地已结束发送记录").performClick()
        ui.onNodeWithText("取消").performClick()
        ui.onNodeWithText("Manual.pdf").assertExists()
    }

    @Test
    @Config(qualifiers = "w320dp-h480dp")
    fun largeGalleryKeepsControlsVisibleAndSupportsSelectAll() {
        val batch =
            IncomingShare(
                (1..125).map { Uri.parse("content://gallery/very-long-identifier-" + it + ".jpg") },
                false,
            )
        ui.setContent {
            val c = LocalContext.current
            val scope = rememberCoroutineScope()
            val s = remember {
                HomeDropState(c.applicationContext, scope, mutableStateListOf(batch)).apply {
                    myId = "local"
                    token = "test"
                    renderAuthorized()
                    devices =
                        listOf(
                            RegisteredDevice("other", "Peer", "windows", true, false, null, true),
                            RegisteredDevice("tablet", "Pad", "android", false, false, null, true),
                            RegisteredDevice(
                                "incoming",
                                "Phone",
                                "android",
                                true,
                                false,
                                null,
                                false,
                                true,
                            ),
                        )
                }
            }
            MaterialTheme { Dashboard(s) }
        }
        ui.onNodeWithText("开始发送").assertIsDisplayed().assertIsNotEnabled()
        ui.onNodeWithText("取消").assertIsDisplayed()
        ui.onNodeWithText("请选择接收设备").performClick()
        ui.onNodeWithText("全选接收设备").performClick()
        ui.onNodeWithText("完成选择（2）").performScrollTo().performClick()
        ui.onNodeWithText("开始发送").assertIsDisplayed().assertIsEnabled()
        ui.onNodeWithText("已选 2 台设备").performClick()
        ui.onNodeWithText("Peer · 在线").performScrollTo().performClick()
        ui.onNodeWithText("完成选择（1）").performScrollTo().performClick()
        ui.onNodeWithText("Peer").assertDoesNotExist()
        ui.onNodeWithText("Pad").performClick()
        ui.onNodeWithText("仅网页取件").performScrollTo().performClick()
        ui.onNodeWithText("开始发送").assertIsDisplayed().assertIsEnabled()
        ui.onNodeWithText("仅网页取件").assertIsDisplayed()
        ui.onNodeWithText("取消").performClick()
        ui.onNodeWithText("开始发送").assertDoesNotExist()
    }

    @Test
    fun onlyVerifiedOutgoingPeerDispatchesOnceWithoutConfirmation() {
        val dir = System.getenv("R5_FIXTURE")
        org.junit.Assume.assumeTrue(dir != null)
        val f = org.json.JSONObject(java.io.File(dir, "live.json").readText())
        val base = f.getString("root")
        require(base.startsWith("https://127.0.0.1:"))
        val me =
            org.json.JSONObject(
                R5.call(
                    base,
                    "/api/v1/devices/register",
                    null,
                    "POST",
                    """{"name":"DirectSender","platform":"android"}""",
                )
            )
        val token = me.getString("token")
        val id = f.getString("id")
        R5.call(base, "/api/v1/devices/$id/link", token, "POST")
        val c: android.content.Context = org.robolectric.RuntimeEnvironment.getApplication()
        securePrefs(c)
            .edit()
            .putString("stableId", me.getString("deviceId"))
            .putString(Keys.SERVER_URL, base)
            .putString(Keys.DEVICE_TOKEN, token)
            .putString(Keys.DEVICE_NAME, "DirectSender")
            .commit()
        val info =
            android.content.pm.ProviderInfo().apply {
                authority = "test.homedrop.direct"
                exported = true
                grantUriPermissions = true
                readPermission = android.Manifest.permission.MANAGE_DOCUMENTS
                writePermission = android.Manifest.permission.MANAGE_DOCUMENTS
            }
        val tree =
            org.robolectric.Robolectric.buildContentProvider(TestTree::class.java)
                .create(info)
                .get()
        val directory=tree.createDocument(tree.root,android.provider.DocumentsContract.Document.MIME_TYPE_DIR,"Inbox")
        Spaces.select(c,Space.NORMAL,android.provider.DocumentsContract.buildTreeDocumentUri(info.authority,directory),token)
        val files =
            (1..2).map {
                val doc = tree.createDocument(tree.root, "image/png", "image-$it.png")
                val uri = android.provider.DocumentsContract.buildDocumentUri(info.authority, doc)
                c.contentResolver.openOutputStream(uri)!!.use { out -> out.write(it) }
                uri
            }
        val share = IncomingShare(files, true)
        var notifications = 0
        lateinit var state: HomeDropState
        ui.setContent {
            val scope = rememberCoroutineScope()
            state = remember {
                HomeDropState(c, scope, mutableStateListOf())
            }
            LaunchedEffect(state){state.checkNormal(true);state.refreshIdentity()}
            if(state.businessReady()) MaterialTheme { Send(state, share, { error("cancelled") }, { notifications++ }) }
        }
        ui.waitUntil(timeoutMillis = 15000) { state.uploads.firstOrNull()?.kind == "waiting" }
        ui.runOnIdle {
            check(notifications == 1 && state.uploads.single().deviceId == id)
            check(state.uploads.single().name.startsWith("DirectSender->"))
            check(!java.io.File(state.uploads.single().uri.path!!).exists())
        }
        check(Uploader.fetchHistory(base, token, "sent")!!.size == 1)
    }

    @Test
    fun missingDirectoryOnlyShowsSetupAndRegistration(){
        ui.setContent{
            val c=LocalContext.current
            val scope=rememberCoroutineScope()
            val s=remember{ HomeDropState(c.applicationContext,scope,mutableStateListOf()) }
            MaterialTheme {SetupOnly(s)}
        }
        ui.onNodeWithText("普通文件接收目录").assertExists()
        ui.onNodeWithText("选择接收目录").assertExists()
        ui.onNodeWithText("注册本机").assertExists()
        ui.onNodeWithText("恢复身份").assertExists()
        ui.onNodeWithText("尚未注册，请先完成设备注册").assertExists()
        ui.onNodeWithText("发送文件").assertDoesNotExist()
        ui.onNodeWithText("传输").assertDoesNotExist()
    }
    @Test
    fun shareUsesFocusedSurfaceAndCancelReturnsToCaller(){
        var returned=false
        ui.setContent{
            val c=LocalContext.current
            val scope=rememberCoroutineScope()
            val s=remember{HomeDropState(c.applicationContext,scope,mutableStateListOf(IncomingShare(listOf(Uri.parse("content://example.org/shared")),false)))}
            MaterialTheme {ShareFlow(s){returned=true}}
        }
        ui.onNodeWithText("首页").assertDoesNotExist()
        ui.onNodeWithText("返回来源应用").performClick()
        ui.runOnIdle{check(returned)}
    }
}
