# Il servizio privilegiato è istanziato da Shizuku per nome classe (vedi anche
# privileged/consumer-rules.pro). I metodi di sistema sono invocati via reflection su classi
# del framework, che R8 non tocca.
-keep class com.simrelay.privileged.PrivilegedService { *; }
-keep class com.simrelay.privileged.IPrivilegedService { *; }
-keep class com.simrelay.privileged.IPrivilegedService$* { *; }

# Ricevitori e servizi dichiarati nel manifest sono già mantenuti da AAPT.
