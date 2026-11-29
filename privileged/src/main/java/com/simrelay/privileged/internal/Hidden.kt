package com.simrelay.privileged.internal

import android.os.IBinder
import java.lang.reflect.Method
import java.lang.reflect.Modifier

/**
 * Accesso via reflection ai servizi binder di sistema.
 *
 * Gira SOLO dentro il processo privilegiato (Shizuku UserService, uid shell), mai nel
 * processo dell'app. Le firme dei metodi nascosti cambiano tra versioni Android e possono
 * essere alterate dai produttori: per questo i metodi vengono risolti per nome + numero di
 * argomenti, e in caso di mancata corrispondenza l'errore riporta le firme realmente presenti
 * sul dispositivo (informazione essenziale per adattare la PoC a One UI).
 */
internal object Hidden {

    const val SHELL_PACKAGE = "com.android.shell"

    fun getService(name: String): IBinder? {
        val sm = Class.forName("android.os.ServiceManager")
        return sm.getMethod("getService", String::class.java).invoke(null, name) as IBinder?
    }

    fun listServices(): List<String> {
        val sm = Class.forName("android.os.ServiceManager")
        @Suppress("UNCHECKED_CAST")
        val arr = sm.getMethod("listServices").invoke(null) as Array<String>?
        return arr?.toList().orEmpty()
    }

    /** Ottiene il proxy AIDL: es. asInterface("com.android.internal.telephony.ISub", "isub"). */
    fun asInterface(aidlClass: String, serviceName: String): Any {
        val binder = getService(serviceName)
            ?: throw IllegalStateException("Servizio di sistema '$serviceName' non disponibile")
        val stub = Class.forName("$aidlClass\$Stub")
        return stub.getMethod("asInterface", IBinder::class.java).invoke(null, binder)
            ?: throw IllegalStateException("asInterface($aidlClass) ha restituito null")
    }

    /**
     * Risolve l'overload di [name] su [cls] compatibile con la prima lista di argomenti
     * candidata (nell'ordine fornito). Restituisce null se nessun candidato è compatibile.
     * Separato da [call] per poter verificare le firme su ogni versione di Android nei test.
     */
    fun resolve(cls: Class<*>, name: String, candidates: List<Array<Any?>>): Pair<Method, Array<Any?>>? {
        val methods = cls.methods.filter { it.name == name && !Modifier.isStatic(it.modifiers) }
        for (args in candidates) {
            val m = methods.firstOrNull { it.parameterCount == args.size && compatible(it, args) } ?: continue
            return m to args
        }
        return null
    }

    /**
     * Invoca il primo overload di [name] il cui elenco di parametri è compatibile con una delle
     * liste di argomenti candidate, nell'ordine fornito.
     */
    fun call(target: Any, name: String, vararg candidates: Array<Any?>): Any? {
        val resolved = resolve(target.javaClass, name, candidates.toList())
        if (resolved == null) {
            val present = target.javaClass.methods.filter { it.name == name }
            throw NoSuchMethodException(
                if (present.isEmpty()) "$name non presente su ${target.javaClass.name}"
                else "Nessun overload compatibile per $name. Firme sul dispositivo: " +
                    present.joinToString { signature(it) }
            )
        }
        val (m, args) = resolved
        try {
            return m.invoke(target, *args)
        } catch (e: java.lang.reflect.InvocationTargetException) {
            throw e.targetException ?: e
        }
    }

    private fun compatible(m: Method, args: Array<Any?>): Boolean =
        m.parameterTypes.zip(args).all { (type, arg) ->
            when {
                arg == null -> !type.isPrimitive
                type.isPrimitive -> boxed(type).isInstance(arg)
                else -> type.isInstance(arg)
            }
        }

    private fun boxed(t: Class<*>): Class<*> = when (t) {
        Int::class.javaPrimitiveType -> Int::class.javaObjectType
        Boolean::class.javaPrimitiveType -> Boolean::class.javaObjectType
        Long::class.javaPrimitiveType -> Long::class.javaObjectType
        else -> t
    }

    fun signature(m: Method): String =
        "${m.name}(${m.parameterTypes.joinToString { it.simpleName }}): ${m.returnType.simpleName}"

    /** Firme dei metodi di un'interfaccia AIDL che contengono una delle parole chiave. */
    fun dumpSignatures(aidlClass: String, keywords: List<String>): List<String> {
        val iface = Class.forName(aidlClass)
        return iface.methods
            .filter { m -> keywords.any { m.name.contains(it, ignoreCase = true) } }
            .map { signature(it) }
            .sorted()
    }

    /** Invoca un getter pubblico o nascosto senza fallire: restituisce null se assente. */
    fun getter(target: Any, name: String): Any? = try {
        target.javaClass.getMethod(name).invoke(target)
    } catch (_: Throwable) {
        null
    }
}
