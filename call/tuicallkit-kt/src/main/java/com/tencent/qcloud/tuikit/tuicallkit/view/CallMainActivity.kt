package com.tencent.qcloud.tuikit.tuicallkit.view

import android.Manifest
import android.app.Activity
import android.app.AppOpsManager
import android.app.PictureInPictureParams
import android.content.Intent
import android.content.pm.ActivityInfo
import android.content.pm.PackageManager
import android.os.Build
import android.os.Bundle
import android.provider.MediaStore
import android.text.TextUtils
import android.util.Log
import android.util.Rational
import android.view.View
import android.widget.FrameLayout
import android.widget.ImageView
import android.widget.TextView
import androidx.activity.enableEdgeToEdge
import androidx.activity.result.contract.ActivityResultContracts
import androidx.core.app.ActivityCompat
import androidx.core.content.ContextCompat
import androidx.core.view.ViewCompat
import androidx.core.view.WindowInsetsCompat
import androidx.core.view.updatePadding
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.lifecycleScope
import com.tencent.cloud.tuikit.engine.common.TUICommonDefine
import com.tencent.qcloud.tuicore.TUICore
import com.tencent.qcloud.tuicore.interfaces.ITUINotification
import com.tencent.qcloud.tuicore.util.TUIBuild
import com.tencent.qcloud.tuikit.tuicallkit.R
import com.tencent.qcloud.tuikit.tuicallkit.beauty.BeautyIntegration
import com.tencent.qcloud.tuikit.tuicallkit.common.data.Constants
import com.tencent.qcloud.tuikit.tuicallkit.common.data.Logger
import com.tencent.qcloud.tuikit.tuicallkit.common.metrics.KeyMetrics
import com.tencent.qcloud.tuikit.tuicallkit.common.utils.DeviceUtils
import com.tencent.qcloud.tuikit.tuicallkit.common.utils.PermissionRequest
import com.tencent.qcloud.tuikit.tuicallkit.manager.CallManager
import com.tencent.qcloud.tuikit.tuicallkit.state.GlobalState
import com.tencent.qcloud.tuikit.tuicallkit.state.ViewState
import com.tencent.qcloud.tuikit.tuicallkit.view.callview.CallView
import com.tencent.qcloud.tuikit.tuicallkit.view.callview.Feature
import com.tencent.qcloud.tuikit.tuicallkit.view.component.incomingbanner.IncomingNotificationBanner
import com.tencent.qcloud.tuikit.tuicallkit.view.component.incomingbanner.NativeCallIdentity
import com.tencent.qcloud.tuikit.tuicallkit.view.component.incomingbanner.NativeCallUiLifecyclePolicy
import com.tencent.qcloud.tuikit.tuicallkit.view.component.inviteuser.InviteUserButton
import com.trtc.tuikit.common.FullScreenActivity
import com.trtc.tuikit.common.imageloader.ImageLoader
import com.trtc.tuikit.common.imageloader.ImageOptions
import com.trtc.tuikit.common.ui.floatwindow.FloatWindowManager
import com.trtc.tuikit.common.util.ToastUtil
import io.trtc.tuikit.atomicx.common.permission.PermissionCallback
import io.trtc.tuikit.atomicx.common.permission.PermissionRequester
import io.trtc.tuikit.atomicxcore.api.call.CallEndReason
import io.trtc.tuikit.atomicxcore.api.call.CallListener
import io.trtc.tuikit.atomicxcore.api.call.CallMediaType
import io.trtc.tuikit.atomicxcore.api.call.CallParticipantStatus
import io.trtc.tuikit.atomicxcore.api.call.CallStore
import io.trtc.tuikit.atomicxcore.api.device.DeviceStore
import io.trtc.tuikit.atomicxcore.api.login.LoginStore
import io.trtc.tuikit.atomicxcore.api.view.CallLayoutTemplate
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.collect
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.launch

class CallMainActivity : FullScreenActivity(), ITUINotification {
    private var callView: CallView? = null
    private var imageFloatIcon: ImageView? = null
    private var imageBeautyIcon: ImageView? = null
    private var inviteUserButton: FrameLayout? = null
    private var callEndHintView: TextView? = null
    private var finishActivityJob: Job? = null
    private var idleFinishJob: Job? = null
    private var callLifecycleAttached = false
    private var permissionRequestInFlight = false
    private var permissionRequestGeneration = 0L
    private var pendingMediaPermission: MediaPermissionResult? = null
    private var mediaPermissionsGranted = false
    private var grantedMediaIdentity: NativeCallIdentity? = null
    private var grantedMediaType: CallMediaType? = null
    private var preparedMediaIdentity: NativeCallIdentity? = null
    private var displayedCallIdentity: NativeCallIdentity? = null
    private var renderedCallIdentity: NativeCallIdentity? = null
    private data class MediaPermissionResult(
        val identity: NativeCallIdentity,
        val mediaType: CallMediaType?,
        val granted: Boolean,
    )

    private data class AnswerPermissionRequest(
        val generation: Long,
        val identity: NativeCallIdentity,
        val mediaType: CallMediaType?,
    )

    private var answerPermissionRequest: AnswerPermissionRequest? = null
    private val answerPermissionLauncher = registerForActivityResult(ActivityResultContracts.RequestMultiplePermissions()) {
        val request = answerPermissionRequest ?: return@registerForActivityResult
        answerPermissionRequest = null
        if (request.generation != permissionRequestGeneration) {
            requestCallPermissions()
            return@registerForActivityResult
        }
        val granted = requiredAnswerPermissions(request.mediaType).all {
            ContextCompat.checkSelfPermission(this, it) == PackageManager.PERMISSION_GRANTED
        }
        completeMediaPermissionRequest(
            request.generation, MediaPermissionResult(request.identity, request.mediaType, granted)
        )
    }

    private val callStatusObserver = object : CallListener() {
        override fun onCallEnded(callId: String, mediaType: CallMediaType, reason: CallEndReason, userId: String) {
            runOnUiThread {
                val endingIdentity = displayedCallIdentity?.takeIf { it.callId == callId }
                    ?: return@runOnUiThread
                if (hasDifferentSdkCall(endingIdentity)) return@runOnUiThread
                handleCallEnded(endingIdentity, reason, userId)
            }
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        enableEdgeToEdge()
        super.onCreate(savedInstanceState)
        if (isStaleNotificationIntent(intent)) {
            finish()
            return
        }
        DeviceUtils.setScreenLockParams(window)
        if (TUIBuild.getVersionInt() >= Build.VERSION_CODES.O_MR1) {
            setShowWhenLocked(true)
            setTurnScreenOn(true)
        }
        setContentView(R.layout.tuicallkit_activity_call_kit)
        applyWindowInsets()
        requestedOrientation = when (GlobalState.instance.orientation) {
            Constants.Orientation.Portrait -> ActivityInfo.SCREEN_ORIENTATION_PORTRAIT
            Constants.Orientation.LandScape -> ActivityInfo.SCREEN_ORIENTATION_SENSOR_LANDSCAPE
            else -> ActivityInfo.SCREEN_ORIENTATION_UNSPECIFIED
        }
        callEndHintView = findViewById(R.id.tv_call_end_hint)
        bindDisplayedCall(currentCallIdentity())
        callLifecycleAttached = true
        CallStore.shared.addListener(callStatusObserver)
        lifecycleScope.launchWhenStarted {
            val state = CallStore.shared.observerState
            combine(state.selfInfo, state.activeCall) { self, call ->
                Triple(self.status, currentCallIdentity(), call.mediaType)
            }.distinctUntilChanged().collect { (status, identity, _) ->
                if (status == CallParticipantStatus.None) {
                    scheduleIdleCallFinish()
                    return@collect
                }
                idleFinishJob?.cancel()
                idleFinishJob = null
                // Outgoing calls may receive their call ID after Activity creation.
                bindDisplayedCall(identity)
                if (status == CallParticipantStatus.Accept) {
                    Log.i(TAG, "Call accepted")
                    if (isCallUiVisible() && prepareMediaIfNeeded(currentCallIdentity())) {
                        CallManager.instance.startForegroundService()
                    }
                    val groupId = CallStore.shared.observerState.activeCall.value.chatGroupId
                    val inviteeSize = CallStore.shared.observerState.activeCall.value.inviteeIds.size
                    val mediaType = CallStore.shared.observerState.activeCall.value.mediaType
                    if (mediaType == CallMediaType.Video && groupId.isEmpty() && inviteeSize == 1) {
                        addBeautyView()
                    }
                }
            }
        }
        TUICore.registerEvent(KEY_EXTENSION_NAME, NOTIFY_START_ACTIVITY, this)
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        if (isStaleNotificationIntent(intent)) return
        setIntent(intent)
        if (IncomingNotificationBanner.isNotificationIntent(intent)) clearPendingCallFinish()
        bindDisplayedCall(currentCallIdentity())
        requestCallPermissions()
    }

    private fun applyWindowInsets() {
        val rootView = findViewById<View>(R.id.root_container)
        ViewCompat.setOnApplyWindowInsetsListener(rootView) { view, windowInsets ->
            val insets = windowInsets.getInsets(WindowInsetsCompat.Type.systemBars())
            view.updatePadding(bottom = insets.bottom)
            windowInsets
        }
    }

    private fun initView() {
        val callStatus = CallStore.shared.observerState.selfInfo.value.status
        if (CallParticipantStatus.None == callStatus) {
            finishCallMainActivity()
            return
        }
        val identity = currentCallIdentity()
        if (callView != null && renderedCallIdentity == identity) return
        renderedCallIdentity = identity
        val callId = CallStore.shared.observerState.activeCall.value.callId
        KeyMetrics.countUV(KeyMetrics.EventId.WAKEUP, callId)
        setBackground()
        addCallView()
        addFloatButton()
        addInviteButton()
        FloatWindowManager.sharedInstance().dismiss()
        CallManager.instance.viewState.router.set(ViewState.ViewRouter.FullView)
    }

    private fun finishCallMainActivity() {
        if (isFinishing || isDestroyed) {
            return
        }
        invalidatePendingMediaRequest()
        idleFinishJob?.cancel()
        idleFinishJob = null
        Log.i(TAG, "stage=native_call event=call_ui_finished")
        callView?.removeAllViews()
        if (TUIBuild.getVersionInt() >= Build.VERSION_CODES.LOLLIPOP && isTaskRoot) {
            finishAndRemoveTask()
        } else {
            finish()
        }
    }

    private fun addCallView() {
        val callViewContainer = findViewById<FrameLayout>(R.id.call_view_container)
        callViewContainer?.removeAllViews()
        callView?.removeAllViews()
        callView = CallView(this)
        val chatGroupId = CallStore.shared.observerState.activeCall.value.chatGroupId
        val inviteeIdListSize = CallStore.shared.observerState.activeCall.value.inviteeIds.size
        if (inviteeIdListSize == 1 && chatGroupId.isEmpty()) {
            callView?.setLayoutTemplate(CallLayoutTemplate.Float)
        } else {
            callView?.setLayoutTemplate(CallLayoutTemplate.Grid)
        }
        val featuresToDisable = mutableListOf<Feature>()
        if (!GlobalState.instance.enableAITranscriber) {
            featuresToDisable.add(Feature.AI_TRANSCRIBER)
        }
        if (!GlobalState.instance.enableVirtualBackground) {
            featuresToDisable.add(Feature.VIRTUAL_BACKGROUND)
        }
        if (featuresToDisable.isNotEmpty()) {
            callView?.disableFeatures(featuresToDisable)
        }
        val view = GlobalState.instance.callAdapter?.onCreateMainView(callView!!) ?: callView
        callViewContainer?.addView(view)
    }

    private fun addBeautyView() {
        imageBeautyIcon = findViewById(R.id.iv_beauty)
        imageBeautyIcon?.visibility =
            if (BeautyIntegration.isSupportTEBeauty() && !isInPipModeSafe()) View.VISIBLE else View.GONE
        imageBeautyIcon?.setOnClickListener {
            BeautyIntegration.showBeautyDialog(this)
        }
    }

    private fun addFloatButton() {
        imageFloatIcon = findViewById(R.id.image_float_icon)
        imageFloatIcon?.setOnClickListener {
            if (FloatWindowManager.sharedInstance().isPictureInPictureSupported) {
                enterPictureInPictureModeWithBuild()
            }
        }
    }

    private fun addInviteButton() {
        inviteUserButton = findViewById(R.id.rl_layout_invite_user)
        if (shouldShowInviteButton()) {
            inviteUserButton?.visibility = View.VISIBLE
            inviteUserButton?.addView(InviteUserButton(this))
            return
        }
        inviteUserButton?.visibility = View.GONE
    }

    private fun shouldShowInviteButton(): Boolean {
        val chatGroupId = CallStore.shared.observerState.activeCall.value.chatGroupId
        return !chatGroupId.isNullOrEmpty()
    }

    private fun setBackground() {
        val imageBackground = findViewById<ImageView>(R.id.img_view_background)
        val selfUser = CallStore.shared.observerState.selfInfo.value
        val option = ImageOptions.Builder().setPlaceImage(R.drawable.tuicallkit_ic_avatar).setBlurEffect(80f).build()
        ImageLoader.load(this, imageBackground, selfUser.avatarURL, option)
        imageBackground?.setColorFilter(ContextCompat.getColor(this, R.color.callkit_color_blur_mask))
    }

    private fun handleCallAcceptAction() {
        if (intent.action == Constants.ACCEPT_CALL_ACTION) {
            val actionIntent = Intent(intent)
            intent.action = null
            IncomingNotificationBanner.handleNotificationAction(this, actionIntent)
        }
    }

    internal fun requestIncomingAnswer() {
        if (permissionRequestInFlight) return
        val answer = IncomingNotificationBanner.createActionIntent(this, Constants.ACCEPT_CALL_ACTION) ?: return
        setIntent(answer)
        requestCallPermissions()
    }

    override fun onPostResume() {
        super.onPostResume()
        requestCallPermissions()
    }

    private fun requestCallPermissions() {
        if (!callLifecycleAttached || isFinishing || isDestroyed) return
        // Expired notification bindings prohibit actions, not terminal-state cleanup.
        val self = CallStore.shared.observerState.selfInfo.value
        if (self.status == CallParticipantStatus.None) {
            finishCallMainActivity()
            return
        }
        if (permissionRequestInFlight || answerPermissionRequest != null ||
            !isCallUiVisible() || isStaleNotificationIntent(intent)
        ) return
        val requestedIdentity = currentCallIdentity()
        bindDisplayedCall(requestedIdentity)
        val mediaType = CallStore.shared.observerState.activeCall.value.mediaType
        val previousResult = pendingMediaPermission
        pendingMediaPermission = null
        if (previousResult != null && previousResult.identity == requestedIdentity && previousResult.mediaType == mediaType) {
            applyMediaPermission(previousResult)
            return
        }
        if (self.status == CallParticipantStatus.Waiting && !isCaller(self.id) &&
            intent.action != Constants.ACCEPT_CALL_ACTION) {
            // Ringing and declining do not need microphone or camera access.
            initView()
            return
        }
        permissionRequestInFlight = true
        val requestGeneration = ++permissionRequestGeneration
        mediaPermissionsGranted = false
        grantedMediaIdentity = null
        grantedMediaType = null
        if (self.status == CallParticipantStatus.Waiting && !isCaller(self.id)) {
            // Keep the OS permission dialog in this task and request only the media needed to answer.
            answerPermissionRequest = AnswerPermissionRequest(requestGeneration, requestedIdentity, mediaType)
            answerPermissionLauncher.launch(requiredAnswerPermissions(mediaType))
            return
        }
        PermissionRequest.requestPermissions(
            application, mediaType,
            object : PermissionCallback() {
                override fun onGranted() = completeMediaPermissionRequest(
                    requestGeneration, MediaPermissionResult(requestedIdentity, mediaType, true)
                )

                override fun onDenied() = completeMediaPermissionRequest(
                    requestGeneration, MediaPermissionResult(requestedIdentity, mediaType, false)
                )
            })
    }

    private fun requiredAnswerPermissions(mediaType: CallMediaType?): Array<String> =
        if (mediaType == CallMediaType.Video) {
            arrayOf(Manifest.permission.RECORD_AUDIO, Manifest.permission.CAMERA)
        } else {
            arrayOf(Manifest.permission.RECORD_AUDIO)
        }

    private fun completeMediaPermissionRequest(generation: Long, result: MediaPermissionResult) {
        runOnUiThread {
            if (!permissionRequestInFlight || generation != permissionRequestGeneration ||
                isFinishing || isDestroyed
            ) return@runOnUiThread
            permissionRequestInFlight = false
            // The permission Activity can report its result before the call screen has resumed.
            pendingMediaPermission = result
            requestCallPermissions()
        }
    }

    private fun applyMediaPermission(result: MediaPermissionResult) {
        val self = CallStore.shared.observerState.selfInfo.value
        if (!result.granted) {
            if (self.status != CallParticipantStatus.None && !isCaller(self.id)) {
                CallManager.instance.reject(null)
            }
            finishCallMainActivity()
            return
        }
        mediaPermissionsGranted = true
        grantedMediaIdentity = result.identity
        grantedMediaType = result.mediaType
        prepareMediaIfNeeded(result.identity)
        initView()
        if (self.status == CallParticipantStatus.Accept || isCaller(self.id)) {
            CallManager.instance.startForegroundService()
        }
        handleCallAcceptAction()
    }

    private fun currentCallIdentity(): NativeCallIdentity = NativeCallIdentity(
        CallStore.shared.observerState.activeCall.value.callId,
        LoginStore.shared.sdkAppID,
        CallStore.shared.observerState.selfInfo.value.id,
    )

    private fun prepareMediaIfNeeded(identity: NativeCallIdentity): Boolean {
        if (!mediaPermissionsGranted || grantedMediaIdentity != identity || identity != currentCallIdentity() ||
            isFinishing || isDestroyed || !isCallUiVisible() || isStaleNotificationIntent(intent)
        ) return false
        val self = CallStore.shared.observerState.selfInfo.value
        if (self.status == CallParticipantStatus.None ||
            (!isCaller(self.id) && self.status != CallParticipantStatus.Accept)
        ) return false
        val mediaType = CallStore.shared.observerState.activeCall.value.mediaType ?: return false
        if (grantedMediaType != mediaType) return false
        if (preparedMediaIdentity != identity) {
            setAudioDeviceRoute(mediaType)
            openDeviceMediaForMediaType(mediaType)
            preparedMediaIdentity = identity
        }
        return true
    }

    private fun isStaleNotificationIntent(intent: Intent?): Boolean =
        IncomingNotificationBanner.isNotificationIntent(intent) &&
            !IncomingNotificationBanner.isCurrentNotificationIntent(intent)

    private fun isCallUiVisible(): Boolean =
        lifecycle.currentState.isAtLeast(Lifecycle.State.STARTED) || isInPipModeSafe()

    private fun bindDisplayedCall(identity: NativeCallIdentity) {
        if (identity.callId.isBlank() || displayedCallIdentity == identity) return
        clearPendingCallFinish()
        displayedCallIdentity = identity
        IncomingNotificationBanner.onCallUiPresented(identity)
    }

    private fun clearPendingCallFinish() {
        finishActivityJob?.cancel()
        finishActivityJob = null
        callEndHintView?.apply {
            visibility = View.GONE
            text = ""
        }
    }

    private fun hasDifferentSdkCall(identity: NativeCallIdentity): Boolean {
        return NativeCallUiLifecyclePolicy.hasDifferentActiveCall(identity, currentCallIdentity(),
            CallStore.shared.observerState.selfInfo.value.status == CallParticipantStatus.None)
    }

    private fun scheduleIdleCallFinish() {
        if (idleFinishJob?.isActive == true) return
        val endingIdentity = displayedCallIdentity
        invalidatePendingMediaRequest()
        idleFinishJob = lifecycleScope.launch {
            // Let the ordinary end callback show its one-second reason first.
            delay(CALL_END_HINT_DURATION_MS + 100L)
            if (NativeCallUiLifecyclePolicy.shouldFinishIdleCall(endingIdentity, displayedCallIdentity,
                    CallStore.shared.observerState.selfInfo.value.status == CallParticipantStatus.None)) {
                Log.i(TAG, "stage=native_call event=idle_call_ui_cleanup")
                finishCallMainActivity()
            }
        }
    }

    private fun invalidatePendingMediaRequest() {
        permissionRequestInFlight = false
        permissionRequestGeneration++
        pendingMediaPermission = null
        mediaPermissionsGranted = false
        grantedMediaIdentity = null
        grantedMediaType = null
    }

    override fun onDestroy() {
        super.onDestroy()
        if (!callLifecycleAttached) return
        invalidatePendingMediaRequest()
        TUICore.unRegisterEvent(this)
        finishActivityJob?.cancel()
        idleFinishJob?.cancel()
        CallStore.shared.removeListener(callStatusObserver)
        CallManager.instance.stopForegroundService()
        BeautyIntegration.resetBeauty()
        Logger.i(TAG, "onDestroy")
    }

    override fun onUserLeaveHint() {
        val hasAudioPermission = PermissionRequester.newInstance(Manifest.permission.RECORD_AUDIO).has()
        if (!hasAudioPermission) {
            return
        }
        val hasVideoPermission = PermissionRequester.newInstance(Manifest.permission.CAMERA).has()
        val mediaType = CallStore.shared.observerState.activeCall.value.mediaType
        if (mediaType == CallMediaType.Video && !hasVideoPermission) {
            return
        }
        enterPictureInPictureModeWithBuild()
    }

    override fun onPictureInPictureModeChanged(isInPictureInPictureMode: Boolean) {
        super.onPictureInPictureModeChanged(isInPictureInPictureMode)
        imageFloatIcon?.visibility = if (isInPictureInPictureMode) View.GONE else View.VISIBLE
        imageBeautyIcon?.visibility = if (isInPictureInPictureMode) View.GONE else View.VISIBLE
        if (shouldShowInviteButton()) {
            inviteUserButton?.visibility = if (isInPictureInPictureMode) View.GONE else View.VISIBLE
        }
        if (isInPictureInPictureMode) {
            callView?.setLayoutTemplate(CallLayoutTemplate.Pip)
        } else {
            hangupOnPipWindowClose()
        }
    }

    private fun hangupOnPipWindowClose() {
        if (lifecycle.currentState != Lifecycle.State.CREATED) {
            return
        }
        val callerId = CallStore.shared.observerState.activeCall.value.inviterId
        val selfId = CallStore.shared.observerState.selfInfo.value.id
        val selfStatus = CallStore.shared.observerState.selfInfo.value.status
        Logger.i(TAG, "PiP window closed")
        if (selfId == callerId) {
            CallManager.instance.hangup(null)
            return
        }
        if (selfStatus == CallParticipantStatus.Waiting) {
            CallManager.instance.reject(null)
        } else {
            CallManager.instance.hangup(null)
        }
    }

    private fun enterPictureInPictureModeWithBuild() {
        if (!lifecycle.currentState.isAtLeast(Lifecycle.State.RESUMED)) {
            return
        }
        if (TUIBuild.getVersionInt() >= Build.VERSION_CODES.O && hasPipModePermission()) {
            val pictureInPictureParams: PictureInPictureParams.Builder = PictureInPictureParams.Builder()
            val floatViewWidth = resources.getDimensionPixelSize(R.dimen.callkit_video_small_view_width)
            val floatViewHeight = resources.getDimensionPixelSize(R.dimen.callkit_video_small_view_height)
            val aspectRatio = Rational(floatViewWidth, floatViewHeight)
            pictureInPictureParams.setAspectRatio(aspectRatio).build()
            val requestPipSuccess = this.enterPictureInPictureMode(pictureInPictureParams.build())
            if (!requestPipSuccess) {
                CallManager.instance.viewState.enterPipMode.set(false)
                return
            }
        } else {
            Logger.w(TAG, "current version (" + Build.VERSION.SDK_INT + ") does not support picture-in-picture")
        }
    }

    private fun hasPipModePermission(): Boolean {
        val appOpsManager = this.getSystemService(APP_OPS_SERVICE) as AppOpsManager
        val hasPipModePermission =
            (AppOpsManager.MODE_ALLOWED == appOpsManager.checkOpNoThrow(
                AppOpsManager.OPSTR_PICTURE_IN_PICTURE,
                this.applicationInfo.uid,
                this.packageName
            ))
        if (!hasPipModePermission) {
            ToastUtil.toastShortMessage(getString(R.string.callkit_enter_pip_mode_fail_hint))
        }
        return hasPipModePermission
    }

    private fun openDeviceMediaForMediaType(mediaType: CallMediaType) {
        DeviceStore.shared().openLocalMicrophone(null)
        if (mediaType == CallMediaType.Video) {
            BeautyIntegration.setupVideoProcessor()
            DeviceStore.shared().openLocalCamera(true, null)
        }
    }

    private fun getEndCallHintText(reason: CallEndReason, userId: String): String? {
        val activeCall = CallStore.shared.observerState.activeCall.value
        val selfInfo = CallStore.shared.observerState.selfInfo.value
        if (activeCall.inviteeIds.size > 1 || activeCall.chatGroupId.isNotEmpty() || selfInfo.id == userId) {
            return null
        }
        return when (reason) {
            CallEndReason.Hangup -> getString(R.string.callkit_toast_other_party_hung_up)
            CallEndReason.Reject -> getString(R.string.callkit_toast_other_party_declined)
            CallEndReason.NoResponse -> getString(R.string.callkit_toast_other_party_no_response)
            CallEndReason.LineBusy -> getString(R.string.callkit_toast_other_party_busy)
            CallEndReason.Canceled -> getString(R.string.callkit_toast_other_party_cancelled)
            else -> null
        }
    }

    private fun handleCallEnded(identity: NativeCallIdentity, reason: CallEndReason, userId: String) {
        val endHintText = getEndCallHintText(reason, userId)
        if (endHintText.isNullOrEmpty()) {
            finishCallMainActivity()
            return
        }
        showEndCallHint(endHintText, identity)
    }

    private fun showEndCallHint(text: String, identity: NativeCallIdentity) {
        finishActivityJob?.cancel()
        callEndHintView?.apply {
            alpha = 1f
            visibility = View.VISIBLE
            this.text = text
        }
        finishActivityJob = lifecycleScope.launch {
            delay(CALL_END_HINT_DURATION_MS)
            if (displayedCallIdentity == identity && !hasDifferentSdkCall(identity)) {
                finishCallMainActivity()
            }
        }
    }

    private fun setAudioDeviceRoute(mediaType: CallMediaType) {
        if (CallMediaType.Video == mediaType) {
            CallManager.instance.selectAudioPlaybackDevice(TUICommonDefine.AudioPlaybackDevice.Speakerphone)
        } else {
            CallManager.instance.selectAudioPlaybackDevice(TUICommonDefine.AudioPlaybackDevice.Earpiece)
        }
    }

    private fun isCaller(userId: String): Boolean {
        val callerId = CallStore.shared.observerState.activeCall.value.inviterId
        return callerId == userId
    }

    private fun Activity.isInPipModeSafe(): Boolean {
        return if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.N) {
            try {
                isInPictureInPictureMode
            } catch (e: Exception) {
                Logger.e(TAG, "isInPictureInPictureMode failed. {Device:${Build.MODEL},Exception:$e}")
                false
            }
        } else {
            false
        }
    }

    override fun onNotifyEvent(key: String?, subKey: String?, param: MutableMap<String?, Any?>) {
        if (TextUtils.equals(key, KEY_EXTENSION_NAME) && TextUtils.equals(subKey, NOTIFY_START_ACTIVITY)) {
            if (param.containsKey("requestCode")) {
                mStartActivityRequestCode = param["requestCode"] as? Int ?: 0
                if (ContextCompat.checkSelfPermission(
                        this,
                        Manifest.permission.READ_EXTERNAL_STORAGE
                    ) == PackageManager.PERMISSION_GRANTED
                ) {
                    val intentToPickPic = Intent(Intent.ACTION_PICK, MediaStore.Video.Media.EXTERNAL_CONTENT_URI)
                    intentToPickPic.setDataAndType(MediaStore.Images.Media.EXTERNAL_CONTENT_URI, PICK_CONTENT_ALL)
                    startActivityForResult(intentToPickPic, mStartActivityRequestCode)
                } else {
                    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.M) {
                        ActivityCompat.requestPermissions(
                            this,
                            arrayOf(Manifest.permission.READ_EXTERNAL_STORAGE),
                            REQUEST_CODE_PERMISSIONS
                        )
                    }
                }
            }
        }
    }

    public override fun onActivityResult(requestCode: Int, resultCode: Int, data: Intent?) {
        super.onActivityResult(requestCode, resultCode, data)
        val param: MutableMap<String?, Any?> = HashMap<String?, Any?>()
        param.put("requestCode", requestCode)
        param.put("resultCode", resultCode)
        param.put("data", data)
        TUICore.callService(KEY_EXTENSION_NAME, METHOD_ACTIVITY_RESULT, param)
    }

    override fun onRequestPermissionsResult(requestCode: Int, permissions: Array<String?>, grantResults: IntArray) {
        if (requestCode == REQUEST_CODE_PERMISSIONS) {
            val intentToPickPic = Intent(Intent.ACTION_PICK, MediaStore.Video.Media.EXTERNAL_CONTENT_URI)
            intentToPickPic.setDataAndType(MediaStore.Images.Media.EXTERNAL_CONTENT_URI, PICK_CONTENT_ALL)
            startActivityForResult(intentToPickPic, mStartActivityRequestCode)
        } else {
            super.onRequestPermissionsResult(requestCode, permissions, grantResults)
        }
    }

    companion object {
        private const val TAG = "CallMainActivity"
        private const val CALL_END_HINT_DURATION_MS = 1000L
        private const val KEY_EXTENSION_NAME: String = "TEBeautyExtension"
        private const val NOTIFY_START_ACTIVITY: String = "onStartActivityNotifyEvent"
        private const val METHOD_ACTIVITY_RESULT: String = "onActivityResult"
        private const val PICK_CONTENT_ALL: String = "image/*|video/*"
        private const val REQUEST_CODE_PERMISSIONS: Int = 1001

        private var mStartActivityRequestCode = 0
    }
}
