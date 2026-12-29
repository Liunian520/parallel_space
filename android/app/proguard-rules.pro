# Bcore（AAR）里的 BlackBoxCore.getProcessName 被补丁改成直接调用这个方法。
# 名字必须保持不变，否则 attach 会 NoSuchMethodError，首页再次卡在引擎未就绪。
-keep class com.parallelspace.parallel_space.ProcessNameCompat {
    public static java.lang.String get(android.content.Context);
}

# AAR 自带的规则（consumer proguard）在 minify 打开时也会合并；这里再写一遍，避免漏。
-keep class top.niunaijun.blackbox.** { *; }
-keep class top.niunaijun.jnihook.** { *; }
-keep class mirror.** { *; }

# black-reflection.jar 没有 consumer ProGuard。Flutter 3.47 的 release 会开 R8 full mode，
# 从应用静态调用图看这 21 个类像是没人用，于是整包删掉或改名。
# BlackBoxCore.<clinit> 构造单例时会调用 BlackReflection.create；类被收掉后初始化失败，
# ART 随后抛 NoClassDefFoundError: top.niunaijun.blackbox.BlackBoxCore。
# 注解类型名必须保持原样，create() 靠它们在接口上找目标类。
-keep class top.niunaijun.blackreflection.** { *; }

# AAR 里的 hidden-API 镜像（black.android.** 等，约 900 个接口）只通过上述注解被反射调用。
# 不 keep 时 R8 把它们收成空接口并改名（例如 UserHandleStatic → hk0），
# @BClassName 一并丢失，create() 返回 null，单例构造失败。
-keep class black.** { *; }

# AAR 自身已被 R8 收过一遍，剩下 a.a / b.a / b.b / c.a / d.a 这几个反射入口。
-keep class a.a { *; }
-keep class b.a { *; }
-keep class b.b { *; }
-keep class c.a { *; }
-keep class d.a { *; }

# NativeCore 解隐藏 API 失败时调用 FreeReflection。
-keep class me.weishu.reflection.** { *; }

# 镜像接口上的注解是运行时契约，不能被 R8 剥掉。
-keepattributes RuntimeVisibleAnnotations,RuntimeVisibleParameterAnnotations,AnnotationDefault

# 1.3.16：bcore 的 TaskDescriptionCompat.getTaskDescriptionLabel 被字节码补丁改为调用这里
-keep class com.parallelspace.parallel_space.TaskLabelCompat {
    public static java.lang.String label(int, java.lang.CharSequence);
    public static java.lang.String defaultLabel(java.lang.String, int);
    public static java.lang.String customName(java.lang.String, int);
}

# 1.3.35：bcore 字节码补丁按这些名字调用。改名或删掉会导致分身读不到隔离标识，或通知 hook 找不到方法。
-keep class com.parallelspace.parallel_space.CloneIdentityCompat {
    public static java.lang.Object rewrite(java.lang.Object, java.lang.reflect.Method, java.lang.Object[]);
}
-keep class com.parallelspace.parallel_space.CloneNotificationCompat {
    public static java.lang.Object FALLBACK;
    public static java.lang.Object before(java.lang.Object, java.lang.reflect.Method, java.lang.Object[]);
    public static java.lang.Object enqueue(java.lang.Object, java.lang.reflect.Method, java.lang.Object[], int, int);
    public static java.lang.Object cancel(java.lang.Object, java.lang.reflect.Method, java.lang.Object[], int, int);
    public static java.lang.Object createChannels(java.lang.Object, java.lang.reflect.Method, java.lang.Object[]);
    public static java.lang.Object createGroups(java.lang.Object, java.lang.reflect.Method, java.lang.Object[]);
    public static java.lang.Object deleteChannel(java.lang.Object, java.lang.reflect.Method, java.lang.Object[]);
    public static java.lang.Object deleteGroup(java.lang.Object, java.lang.reflect.Method, java.lang.Object[]);
    public static java.lang.Object getChannel(java.lang.Object, java.lang.reflect.Method, java.lang.Object[]);
    public static java.lang.Object getChannels(java.lang.Object, java.lang.reflect.Method, java.lang.Object[]);
    public static java.lang.Object getGroups(java.lang.Object, java.lang.reflect.Method, java.lang.Object[]);
    public static void cancelPosted(android.content.Context, java.lang.String, int);
}
-keep class rikka.shizuku.** { *; }

# 1.3.44：Android 17 (API 37 / HyperOS 4.0) IServiceConnection.connected 新增 IBinderSession 参数。
# compileSdk 36 的 android.jar 不含 IBinderSession，必须 dontwarn 且保留 ServiceConnectionCompat。
-dontwarn android.app.IBinderSession
-dontwarn android.location.ILocationCallback
-dontwarn android.os.ICancellationSignal
-dontwarn android.content.IClipboard
-dontwarn android.os.ServiceManager
-dontwarn com.android.internal.telephony.ITelephony
-dontwarn android.telephony.ICellInfoCallback
-dontwarn android.content.pm.ParceledListSlice
-dontwarn android.os.IServiceManager
-dontwarn android.os.Service
-dontwarn android.os.ServiceWithMetadata
-keep class com.parallelspace.parallel_space.ServiceConnectionCompat {
    public static void connected(java.lang.Object, java.lang.Object, java.lang.Object, java.lang.Object, java.lang.Object, boolean);
}

# 1.3.85：Android 15-17（含 OriginOS 7）ClientTransaction.mTransactionItems / LaunchActivityItem.mActivityToken 兼容与 ProxyActivity 兜底诊断
-keep class com.parallelspace.parallel_space.ClientTransactionCompat {
    public static java.lang.Object findLaunchActivityItem(java.lang.Object);
    public static java.lang.Object resolveActivityToken(java.lang.Object, java.lang.Object);
    public static int unboxTaskId(java.lang.Integer);
    public static void onProxyActivityFallback(java.lang.Object);
}
-keep class com.parallelspace.parallel_space.ClientTransactionCompat$DiagnosticSink { *; }
-keep class com.parallelspace.parallel_space.CloneViewBridge { *; }
-keep class com.parallelspace.parallel_space.CloneViewBridge$* { *; }
-keep class com.parallelspace.parallel_space.CloneBridgeProvider { *; }
-keep class com.parallelspace.parallel_space.CloneViewEndpointPolicy { *; }
-keep class com.parallelspace.parallel_space.CloneViewEndpointPolicy$* { *; }
-keep class com.parallelspace.parallel_space.CloneViewFillPolicy { *; }
-keep class com.parallelspace.parallel_space.CloneViewFillPolicy$* { *; }
-keep class com.parallelspace.parallel_space.CloneViewActionPolicy { *; }
-keep class com.parallelspace.parallel_space.CloneViewActionPolicy$* { *; }
-keep class com.parallelspace.parallel_space.CloneLocationPolicy { *; }
-keep class com.parallelspace.parallel_space.CloneLocationPolicy$* { *; }
-keep class com.parallelspace.parallel_space.CloneLocationFile { *; }
-keep class com.parallelspace.parallel_space.CloneLocationFile$* { *; }
-keep class com.parallelspace.parallel_space.CloneLocationStatsFile { *; }
-keep class com.parallelspace.parallel_space.CloneLocationStatsFile$* { *; }
-keep class com.parallelspace.parallel_space.CloneLocationFix { *; }
-keep class com.parallelspace.parallel_space.CloneLocationFix$* { *; }
-keep class com.parallelspace.parallel_space.RoutePhysicsEngine { *; }
-keep class com.parallelspace.parallel_space.RoutePhysicsEngine$* { *; }
-keep class com.parallelspace.parallel_space.LocationRouteService { *; }
-keep class com.parallelspace.parallel_space.LocationRouteService$* { *; }
-keep class com.parallelspace.parallel_space.JoystickMotionPolicy { *; }
-keep class com.parallelspace.parallel_space.JoystickMotionPolicy$* { *; }
-keep class com.parallelspace.parallel_space.LocationJoystickService { *; }
-keep class com.parallelspace.parallel_space.LocationJoystickService$* { *; }
-keep class com.parallelspace.parallel_space.ClonePrivacyFix { *; }
-keep class com.parallelspace.parallel_space.CloneSnapshotStore { *; }
-keep class com.parallelspace.parallel_space.CloneProcessMonitor { *; }
-keep class com.parallelspace.parallel_space.CloneFreeformLauncher { *; }
-keep class com.parallelspace.parallel_space.CloneLanTransfer { *; }
-keep class com.parallelspace.parallel_space.CloneSandboxServer { *; }
-keep class com.parallelspace.parallel_space.UpdateDownloadPolicy { *; }
-keep class com.parallelspace.parallel_space.UpdateDownloadPolicy$* { *; }
-keep class com.parallelspace.parallel_space.CloudflareEdgeOptimizer { *; }
-keep class com.parallelspace.parallel_space.CloudflareEdgeOptimizer$* { *; }
-keep class com.parallelspace.parallel_space.UpdateDownloadService { *; }
-keep class com.parallelspace.parallel_space.UpdateDownloadService$* { *; }
-keep class com.parallelspace.parallel_space.CloneEnvPolicy { *; }
-keep class com.parallelspace.parallel_space.CloneEnvPolicy$* { *; }
-keep class com.parallelspace.parallel_space.CloneEnvFile { *; }
-keep class com.parallelspace.parallel_space.CloneEnvFile$* { *; }
-keep class com.parallelspace.parallel_space.CloneEnvFix { *; }
-keep class com.parallelspace.parallel_space.CloneNotificationRulePolicy { *; }
-keep class com.parallelspace.parallel_space.CloneNotificationRulePolicy$* { *; }
-keep class com.parallelspace.parallel_space.CloneNotificationRuleFile { *; }
-keep class com.parallelspace.parallel_space.CloneNotificationRuleFile$* { *; }
-keep class com.parallelspace.parallel_space.CloneAutoMacroPolicy { *; }
-keep class com.parallelspace.parallel_space.CloneAutoMacroPolicy$* { *; }
-keep class com.parallelspace.parallel_space.CloneAutoMacroFile { *; }
-keep class com.parallelspace.parallel_space.CloneAutoMacroStatsFile { *; }
-keep class com.parallelspace.parallel_space.CloneAutoMacroStatsFile$* { *; }
-keep class com.parallelspace.parallel_space.CloneAutoMacroRunner { *; }
-keep class com.parallelspace.parallel_space.VaultSecurityPolicy { *; }
-keep class com.parallelspace.parallel_space.VaultSecurityPolicy$* { *; }
-keep class com.parallelspace.parallel_space.WebDavBackupPolicy { *; }
-keep class com.parallelspace.parallel_space.WebDavBackupClient { *; }
-keep class com.parallelspace.parallel_space.ShizukuClonePolicy { *; }
-keep class com.parallelspace.parallel_space.ShizukuClonePolicy$* { *; }
-keep class com.parallelspace.parallel_space.ShizukuCloneEngine { *; }
-keep class com.parallelspace.parallel_space.OemCompatRulePolicy { *; }
-keep class com.parallelspace.parallel_space.OemCompatRulePolicy$* { *; }
-keep class com.parallelspace.parallel_space.OemCompatRuleFile { *; }
-keep class com.parallelspace.parallel_space.LinkGateActivity { *; }
-keep class com.parallelspace.parallel_space.LinkGateActivity$* { *; }
-keep class com.parallelspace.parallel_space.DiagnosticCollector { *; }
-keep class com.parallelspace.parallel_space.FileIoCompat { *; }
-keep class com.parallelspace.parallel_space.FileIoCompat$* { *; }
-keep class com.parallelspace.parallel_space.ToolboxVisibilityPolicy { *; }
-keep class com.parallelspace.parallel_space.ToolboxVisibilityPolicy$* { *; }
-keep class com.parallelspace.parallel_space.CloneAppOpsPolicy { *; }
-keep class com.parallelspace.parallel_space.CloneAppOpsPolicy$* { *; }
-keep class com.parallelspace.parallel_space.ClonePermissionFix$AppOpsServiceStub { *; }
-keep class com.parallelspace.parallel_space.ClonePermissionFix$AppOpsServiceStub$* { *; }
-keep class com.parallelspace.parallel_space.CloneActivityClientPolicy { *; }
-keep class com.parallelspace.parallel_space.CloneActivityClientPolicy$* { *; }
-keep class com.parallelspace.parallel_space.CloneActivityClientFix { *; }
-keep class com.parallelspace.parallel_space.CloneActivityClientFix$* { *; }
-keep class com.parallelspace.parallel_space.ToolboxEdgeDockPolicy { *; }
-keep class com.parallelspace.parallel_space.ToolboxEdgeDockPolicy$* { *; }
-keep class com.parallelspace.parallel_space.CloneProviderPolicy { *; }
-keep class com.parallelspace.parallel_space.CloneProviderPolicy$* { *; }
-keep class com.parallelspace.parallel_space.CloneProviderFix { *; }
-keep class com.parallelspace.parallel_space.CloneProviderFix$* { *; }
-keep class com.parallelspace.parallel_space.CloneSplitApkPolicy { *; }
-keep class com.parallelspace.parallel_space.CloneSplitApkPolicy$* { *; }
-keep class com.parallelspace.parallel_space.CloneSplitApkFix { *; }
-keep class com.parallelspace.parallel_space.CloneSplitApkFix$* { *; }
-keep class com.parallelspace.parallel_space.CloneLaunchDiagPolicy { *; }
-keep class com.parallelspace.parallel_space.CloneLaunchDiagPolicy$* { *; }
-keep class com.parallelspace.parallel_space.CloneLaunchDiag { *; }
-keep class com.parallelspace.parallel_space.CloneLaunchDiag$* { *; }
-keep class com.parallelspace.parallel_space.HostAutoMacroPolicy { *; }
-keep class com.parallelspace.parallel_space.HostAutoMacroPolicy$* { *; }
-keep class com.parallelspace.parallel_space.HostAutoMacroRunner { *; }
-keep class com.parallelspace.parallel_space.HostAutoMacroRunner$* { *; }
-keep class com.parallelspace.parallel_space.ClonePrivacyFix$* { *; }
-keep class com.parallelspace.parallel_space.CloneLoginCompatPolicy { *; }
-keep class com.parallelspace.parallel_space.CloneLoginCompatPolicy$* { *; }
-keep class com.parallelspace.parallel_space.CloneLoginCompatFix { *; }
-keep class com.parallelspace.parallel_space.CloneLoginCompatFix$* { *; }
-keep class com.parallelspace.parallel_space.CloneCompatModePolicy { *; }
-keep class com.parallelspace.parallel_space.CloneCompatModePolicy$* { *; }
-keep class com.parallelspace.parallel_space.CloneCompatModeFile { *; }
-keep class com.parallelspace.parallel_space.CloneCompatModeFile$* { *; }
-keep class com.parallelspace.parallel_space.CloneUniversalBinderPolicy { *; }
-keep class com.parallelspace.parallel_space.CloneUniversalBinderPolicy$* { *; }
-keep class com.parallelspace.parallel_space.CloneUniversalBinderFix { *; }
-keep class com.parallelspace.parallel_space.CloneUniversalBinderFix$* { *; }
-keep class com.parallelspace.parallel_space.CloneCrashGuardPolicy { *; }
-keep class com.parallelspace.parallel_space.CloneCrashGuardPolicy$* { *; }
-keep class com.parallelspace.parallel_space.CloneCrashGuardFile { *; }
-keep class com.parallelspace.parallel_space.CloneCrashGuardFile$* { *; }
-keep class com.parallelspace.parallel_space.AppCompatRulePolicy { *; }
-keep class com.parallelspace.parallel_space.AppCompatRulePolicy$* { *; }
-keep class com.parallelspace.parallel_space.AppCompatRuleFile { *; }
-keep class com.parallelspace.parallel_space.AppCompatRuleFile$* { *; }

# 1.3.83/1.3.84：内置无线调试 ADB 引擎（libadb-android + spake2 JNI + BouncyCastle + Conscrypt TLS）
-keep class io.github.muntashirakon.adb.** { *; }
-keep class io.github.muntashirakon.crypto.spake2.** { *; }
-keep class org.conscrypt.** { *; }
-dontwarn org.conscrypt.**
-dontwarn javax.naming.**
-dontwarn dalvik.system.**
-dontwarn org.bouncycastle.**
-dontwarn io.github.muntashirakon.adb.**
-keep class com.parallelspace.parallel_space.WirelessAdbPolicy { *; }
-keep class com.parallelspace.parallel_space.WirelessAdbPolicy$* { *; }
-keep class com.parallelspace.parallel_space.WirelessAdbEngine { *; }
-keep class com.parallelspace.parallel_space.WirelessAdbEngine$* { *; }
-keep class com.parallelspace.parallel_space.WirelessAdbPairingService { *; }
-keep class com.parallelspace.parallel_space.WirelessAdbPairingService$* { *; }
