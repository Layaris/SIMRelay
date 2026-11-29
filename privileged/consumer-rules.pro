# Il servizio privilegiato viene istanziato da Shizuku per nome classe via app_process.
-keep class com.simrelay.privileged.PrivilegedService { *; }
-keep class com.simrelay.privileged.IPrivilegedService** { *; }
