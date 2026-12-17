



















#include <jni.h>
#include <jvmti.h>
#include <windows.h>
#include <string.h>
#include <stdint.h>

#include "intercept_jvmti_slots.h"
#include "MinHook.h"

typedef jvmtiError (JNICALL *TsRedefineFn)(jvmtiEnv *, jint, const jvmtiClassDefinition *);
typedef jvmtiError (JNICALL *TsRetransformFn)(jvmtiEnv *, jint, const jclass *);
typedef jint (JNICALL *TsGetCreatedJavaVMsFn)(JavaVM **, jsize, jsize *);
typedef jvmtiError (*TsMemberRedefineFn)(void *, jint, const jvmtiClassDefinition *);
typedef jvmtiError (*TsMemberRetransformFn)(void *, jint, const jclass *);


static const char *const iv_keep[] = {
    "GetPhase",
    "Allocate",
    "Deallocate",
    "GetNamedModule",
    "SetEventNotificationMode",
    "SetEventCallbacks",
    "GetEnvironmentLocalStorage",
    "SetEnvironmentLocalStorage",
    "GetThreadLocalStorage",
    "SetThreadLocalStorage",
    "GetPotentialCapabilities",
    "GetCapabilities",
    "AddCapabilities",
    "GetLoadedClasses",
    "IsModifiableClass",
    "AddToSystemClassLoaderSearch",
    "SetNativeMethodPrefixes",
    NULL
};
static const char *const iv_gated[] = {
    "RedefineClasses",
    "RetransformClasses",
    NULL
};

static const struct jvmtiInterface_1_ *iv_table = NULL;

static void **iv_slotRedefine    = NULL;
static void **iv_slotRetransform = NULL;


static void *iv_wrapRedefineOrig    = NULL;
static void *iv_wrapRetransformOrig = NULL;


static void *iv_memberRedefine    = NULL;
static void *iv_memberRetransform = NULL;


static TsRedefineFn          iv_trampWrapRedefine      = NULL;
static TsRetransformFn       iv_trampWrapRetransform   = NULL;
static TsMemberRedefineFn    iv_trampMemberRedefine    = NULL;
static TsMemberRetransformFn iv_trampMemberRetransform = NULL;

static int iv_l4RedefineHooked    = 0;
static int iv_l4RetransformHooked = 0;
static int iv_l2RedefineHooked    = 0;
static int iv_l2RetransformHooked = 0;


static void *iv_orig[IV_SLOT_COUNT];
static void **iv_addr[IV_SLOT_COUNT];
static int    iv_stubbed[IV_SLOT_COUNT];
static int    iv_stubCount = 0;

static volatile LONG iv_blockedRedefine    = 0;
static volatile LONG iv_blockedRetransform = 0;
static volatile LONG iv_deniedCalls        = 0;
static volatile LONG iv_ownCalls           = 0;
static volatile LONG iv_tamper             = 0;
static volatile LONG iv_installed          = 0;
static volatile LONG iv_sealed             = 0;
static volatile LONG iv_layers             = 0;
static volatile LONG iv_l1Hits             = 0;
static volatile LONG iv_l4Hits             = 0;
static volatile LONG iv_l2Hits             = 0;
static volatile LONG iv_ownPass           = 0;
static volatile LONG iv_lastOwn           = -1;




static DWORD iv_tls = TLS_OUT_OF_INDEXES;

static int iv_ownGet(void) {
    return iv_tls == TLS_OUT_OF_INDEXES ? 0 : (int) (intptr_t) TlsGetValue(iv_tls);
}

static void iv_ownSet(int value) {
    if (iv_tls != TLS_OUT_OF_INDEXES) {
        TlsSetValue(iv_tls, (LPVOID) (intptr_t) value);
    }
}



static int iv_nameIn(const char *name, const char *const *list) {
    int i;
    for (i = 0; list[i] != NULL; i++) {
        if (strcmp(name, list[i]) == 0) {
            return 1;
        }
    }
    return 0;
}

static int iv_writable(void **address, int count) {
    DWORD old = 0;
    if (address == NULL || count <= 0) {
        return 0;
    }
    return VirtualProtect(address, (SIZE_T) count * sizeof(void *), PAGE_READWRITE, &old) != 0;
}

static int iv_readonly(void **address, int count) {
    DWORD old = 0;
    if (address == NULL || count <= 0) {
        return 0;
    }
    return VirtualProtect(address, (SIZE_T) count * sizeof(void *), PAGE_READONLY, &old) != 0;
}



static BYTE *iv_textStart = NULL;
static SIZE_T iv_textSize = 0;

static void iv_findText(void) {
    HMODULE jvm;
    BYTE *base;
    IMAGE_DOS_HEADER *dos;
    IMAGE_NT_HEADERS *nt;
    IMAGE_SECTION_HEADER *sec;
    int i;

    if (iv_textStart != NULL) {
        return;
    }
    jvm = GetModuleHandleW(L"jvm.dll");
    if (jvm == NULL) {
        return;
    }
    base = (BYTE *) jvm;
    dos = (IMAGE_DOS_HEADER *) base;
    if (dos->e_magic != IMAGE_DOS_SIGNATURE) {
        return;
    }
    nt = (IMAGE_NT_HEADERS *) (base + dos->e_lfanew);
    if (nt->Signature != IMAGE_NT_SIGNATURE) {
        return;
    }
    sec = IMAGE_FIRST_SECTION(nt);
    for (i = 0; i < nt->FileHeader.NumberOfSections; i++) {
        if (memcmp(sec[i].Name, ".text", 5) == 0) {
            iv_textStart = base + sec[i].VirtualAddress;
            iv_textSize = sec[i].Misc.VirtualSize;
            return;
        }
    }
}

static int iv_inText(const void *p) {
    const BYTE *a = (const BYTE *) p;
    return iv_textStart != NULL && a >= iv_textStart && a < iv_textStart + iv_textSize;
}



#define IV_MAX_CALLS 32

typedef struct {
    void *target;
    int offset;
} TsCall;

typedef struct {
    TsCall items[IV_MAX_CALLS];
    int count;
} TsCallList;

static void iv_collectCalls(void *wrapper, TsCallList *list) {
    BYTE *code = (BYTE *) wrapper;
    int i;

    list->count = 0;
    for (i = 0; i < 640 && list->count < IV_MAX_CALLS; i++) {
        void *target = NULL;
        if (code[i] == 0xE8 || code[i] == 0xE9) {
            int32_t rel;
            memcpy(&rel, code + i + 1, 4);
            target = code + i + 5 + rel;
        } else if (code[i] == 0xFF && (code[i + 1] == 0x15 || code[i + 1] == 0x25)) {
            int32_t disp;
            memcpy(&disp, code + i + 2, 4);
            target = *(void **) (code + i + 6 + disp);
        }
        if (target != NULL && iv_inText(target)) {
            int dup = 0;
            int j;
            for (j = 0; j < list->count; j++) {
                if (list->items[j].target == target) {
                    dup = 1;
                    break;
                }
            }
            if (!dup) {
                list->items[list->count].target = target;
                list->items[list->count].offset = i;
                list->count++;
            }
        }
        if (i > 64 && code[i] == 0xCC && code[i + 1] == 0xCC && code[i + 2] == 0xCC) {
            break;
        }
    }
}

static void *iv_pickMember(TsCallList *mine, TsCallList *all, int n) {
    int i;
    int k;
    for (i = 0; i < mine->count; i++) {
        int seen = 0;
        for (k = 0; k < n; k++) {
            int j;
            for (j = 0; j < all[k].count; j++) {
                if (all[k].items[j].target == mine->items[i].target) {
                    seen++;
                    break;
                }
            }
        }
        if (seen == 1) {
            return mine->items[i].target;
        }
    }
    return NULL;
}



static jvmtiError JNICALL iv_l1Redefine(jvmtiEnv *env, jint count,
                                        const jvmtiClassDefinition *defs) {
    InterlockedIncrement(&iv_l1Hits);
    InterlockedExchange(&iv_lastOwn, (LONG) iv_ownGet());
    if (iv_ownGet() > 0) {
        InterlockedIncrement(&iv_ownPass);
        InterlockedIncrement(&iv_ownCalls);
        if (iv_l4RedefineHooked && iv_trampWrapRedefine != NULL) {
            return iv_trampWrapRedefine(env, count, defs);
        }
        if (!iv_l4RedefineHooked && iv_wrapRedefineOrig != NULL) {
            return ((TsRedefineFn) iv_wrapRedefineOrig)(env, count, defs);
        }
        return JVMTI_ERROR_NONE;
    }
    InterlockedIncrement(&iv_blockedRedefine);
    return JVMTI_ERROR_NONE;
}

static jvmtiError JNICALL iv_l1Retransform(jvmtiEnv *env, jint count,
                                           const jclass *classes) {
    InterlockedIncrement(&iv_l1Hits);
    InterlockedExchange(&iv_lastOwn, (LONG) iv_ownGet());
    if (iv_ownGet() > 0) {
        InterlockedIncrement(&iv_ownPass);
        InterlockedIncrement(&iv_ownCalls);
        if (iv_l4RetransformHooked && iv_trampWrapRetransform != NULL) {
            return iv_trampWrapRetransform(env, count, classes);
        }
        if (!iv_l4RetransformHooked && iv_wrapRetransformOrig != NULL) {
            return ((TsRetransformFn) iv_wrapRetransformOrig)(env, count, classes);
        }
        return JVMTI_ERROR_NONE;
    }
    InterlockedIncrement(&iv_blockedRetransform);
    return JVMTI_ERROR_NONE;
}


static jvmtiError iv_l4Redefine(void *self, jint count,
                                const jvmtiClassDefinition *defs) {
    if (iv_ownGet() > 0 && iv_trampWrapRedefine != NULL) {
        return iv_trampWrapRedefine((jvmtiEnv *) self, count, defs);
    }
    InterlockedIncrement(&iv_blockedRedefine);
    return JVMTI_ERROR_NONE;
}

static jvmtiError iv_l4Retransform(void *self, jint count, const jclass *classes) {
    InterlockedIncrement(&iv_l4Hits);
    if (iv_ownGet() > 0 && iv_trampWrapRetransform != NULL) {
        return iv_trampWrapRetransform((jvmtiEnv *) self, count, classes);
    }
    InterlockedIncrement(&iv_blockedRetransform);
    return JVMTI_ERROR_NONE;
}


static jvmtiError iv_l2Redefine(void *self, jint count,
                                const jvmtiClassDefinition *defs) {
    if (iv_ownGet() > 0 && iv_trampMemberRedefine != NULL) {
        return iv_trampMemberRedefine(self, count, defs);
    }
    InterlockedIncrement(&iv_blockedRedefine);
    return JVMTI_ERROR_NONE;
}

static jvmtiError iv_l2Retransform(void *self, jint count, const jclass *classes) {
    InterlockedIncrement(&iv_l2Hits);
    if (iv_ownGet() > 0 && iv_trampMemberRetransform != NULL) {
        return iv_trampMemberRetransform(self, count, classes);
    }
    InterlockedIncrement(&iv_blockedRetransform);
    return JVMTI_ERROR_NONE;
}


static jvmtiError JNICALL iv_deny(void) {
    InterlockedIncrement(&iv_deniedCalls);
    return JVMTI_ERROR_NOT_AVAILABLE;
}



static jvmtiEnv *iv_acquireEnv(JNIEnv *jni) {
    JavaVM *vm = NULL;
    jsize count = 0;
    jvmtiEnv *jvmti = NULL;
    jint rc;



    if (jni != NULL && (*jni)->GetJavaVM(jni, &vm) == JNI_OK && vm != NULL) {
        fprintf(stderr, "[iv] GetJavaVM ok vm=%p\n", (void *) vm);
    } else {
        HMODULE jvm = GetModuleHandleW(L"jvm.dll");
        TsGetCreatedJavaVMsFn getVMs;
        if (jvm == NULL) {
            return NULL;
        }
        getVMs = (TsGetCreatedJavaVMsFn) (void *) GetProcAddress(jvm, "JNI_GetCreatedJavaVMs");
        if (getVMs == NULL) {
            return NULL;
        }
        {
            jint vmrc = getVMs(&vm, 1, &count);
            fprintf(stderr, "[iv] getVMs rc=%d count=%d vm=%p\n", (int) vmrc, (int) count, (void *) vm);
            if (vmrc != JNI_OK || count < 1 || vm == NULL) {
                return NULL;
            }
        }
    }
    rc = (*vm)->GetEnv(vm, (void **) &jvmti, JVMTI_VERSION_1_2);
    fprintf(stderr, "[iv] GetEnv rc=%d env=%p\n", (int) rc, (void *) jvmti);
    if (rc != JNI_OK) {
        return NULL;
    }
    return jvmti;
}


JNIEXPORT jint JNICALL
Java_com_yuan_intercept_agent_NativeLock_install0(JNIEnv *env, jclass klass) {
    jvmtiEnv *jvmti;
    int i;
    int layers = 0;

    (void) env;
    (void) klass;

    if (iv_installed) {
        return 1;
    }
    if (iv_tls == TLS_OUT_OF_INDEXES) {
        iv_tls = TlsAlloc();
        if (iv_tls == TLS_OUT_OF_INDEXES) {
            return -5;
        }
    }
    jvmti = iv_acquireEnv(env);
    if (jvmti == NULL) {
        return -1;
    }
    iv_table = *jvmti;
    iv_findText();

    for (i = 0; i < IV_SLOT_COUNT; i++) {
        iv_addr[i] = (void **) ((char *) iv_table + iv_slots[i].offset);
        iv_orig[i] = *iv_addr[i];
        iv_stubbed[i] = 0;
        if (strcmp(iv_slots[i].name, "RedefineClasses") == 0) {
            iv_slotRedefine = iv_addr[i];
            iv_wrapRedefineOrig = iv_orig[i];
        } else if (strcmp(iv_slots[i].name, "RetransformClasses") == 0) {
            iv_slotRetransform = iv_addr[i];
            iv_wrapRetransformOrig = iv_orig[i];
        }
    }
    if (iv_slotRedefine == NULL || iv_slotRetransform == NULL) {
        return -2;
    }


    if (iv_textStart != NULL && MH_Initialize() == MH_OK) {
        TsCallList redef;
        TsCallList retr;
        TsCallList getLoaded;
        TsCallList all[3];

        iv_collectCalls(iv_wrapRedefineOrig, &redef);
        iv_collectCalls(iv_wrapRetransformOrig, &retr);
        iv_collectCalls((void *) iv_table->GetLoadedClasses, &getLoaded);
        all[0] = redef;
        all[1] = retr;
        all[2] = getLoaded;

        iv_memberRedefine = iv_pickMember(&redef, all, 3);
        iv_memberRetransform = iv_pickMember(&retr, all, 3);

        if (iv_wrapRedefineOrig != NULL &&
            MH_CreateHook(iv_wrapRedefineOrig, (void *) &iv_l4Redefine,
                          (void **) &iv_trampWrapRedefine) == MH_OK &&
            MH_EnableHook(iv_wrapRedefineOrig) == MH_OK) {
            iv_l4RedefineHooked = 1;
            layers++;
        }
        if (iv_wrapRetransformOrig != NULL &&
            MH_CreateHook(iv_wrapRetransformOrig, (void *) &iv_l4Retransform,
                          (void **) &iv_trampWrapRetransform) == MH_OK &&
            MH_EnableHook(iv_wrapRetransformOrig) == MH_OK) {
            iv_l4RetransformHooked = 1;
            layers++;
        }
        if (iv_memberRedefine != NULL && iv_memberRedefine != iv_wrapRedefineOrig &&
            MH_CreateHook(iv_memberRedefine, (void *) &iv_l2Redefine,
                          (void **) &iv_trampMemberRedefine) == MH_OK &&
            MH_EnableHook(iv_memberRedefine) == MH_OK) {
            iv_l2RedefineHooked = 1;
            layers++;
        }
        if (iv_memberRetransform != NULL && iv_memberRetransform != iv_wrapRetransformOrig &&
            MH_CreateHook(iv_memberRetransform, (void *) &iv_l2Retransform,
                          (void **) &iv_trampMemberRetransform) == MH_OK &&
            MH_EnableHook(iv_memberRetransform) == MH_OK) {
            iv_l2RetransformHooked = 1;
            layers++;
        }
    }


    if (iv_writable(iv_slotRedefine, 1)) {
        *iv_slotRedefine = (void *) &iv_l1Redefine;
        iv_readonly(iv_slotRedefine, 1);
        layers++;
    } else {
        return -3;
    }
    if (iv_writable(iv_slotRetransform, 1)) {
        *iv_slotRetransform = (void *) &iv_l1Retransform;
        iv_readonly(iv_slotRetransform, 1);
        layers++;
    } else {
        return -4;
    }

    InterlockedExchange(&iv_layers, layers);
    InterlockedExchange(&iv_installed, 1);
    return IV_SLOT_COUNT;
}



JNIEXPORT jint JNICALL
Java_com_yuan_intercept_agent_NativeLock_seal0(JNIEnv *env, jclass klass) {
    int i;
    int done = 0;

    (void) env;
    (void) klass;

    if (!iv_installed) {
        return -1;
    }
    if (iv_sealed) {
        return iv_stubCount;
    }
    for (i = 0; i < IV_SLOT_COUNT; i++) {
        const char *name = iv_slots[i].name;
        void **slot = iv_addr[i];
        if (slot == NULL || iv_orig[i] == NULL) {
            continue;
        }
        if (iv_nameIn(name, iv_keep) || iv_nameIn(name, iv_gated)) {
            continue;
        }
        if (!iv_writable(slot, 1)) {
            continue;
        }
        *slot = (void *) &iv_deny;
        iv_readonly(slot, 1);
        iv_stubbed[i] = 1;
        done++;
    }
    iv_stubCount = done;
    InterlockedExchange(&iv_sealed, 1);
    return done;
}

JNIEXPORT jint JNICALL
Java_com_yuan_intercept_agent_NativeLock_unseal0(JNIEnv *env, jclass klass) {
    int i;
    int done = 0;

    (void) env;
    (void) klass;

    if (!iv_installed) {
        return -1;
    }
    for (i = 0; i < IV_SLOT_COUNT; i++) {
        if (!iv_stubbed[i]) {
            continue;
        }
        if (!iv_writable(iv_addr[i], 1)) {
            continue;
        }
        *iv_addr[i] = iv_orig[i];
        iv_stubbed[i] = 0;
        done++;
    }
    iv_stubCount = 0;
    InterlockedExchange(&iv_sealed, 0);
    return done;
}



static int iv_entryLooksHooked(void *target) {
    BYTE *p = (BYTE *) target;
    if (p == NULL) {
        return 1;
    }
    return p[0] == 0xE9 || (p[0] == 0x48 && p[1] == 0xB8);
}

JNIEXPORT jint JNICALL
Java_com_yuan_intercept_agent_NativeLock_audit0(JNIEnv *env, jclass klass) {
    int i;
    int fixed = 0;

    (void) env;
    (void) klass;

    if (!iv_installed) {
        return -1;
    }
    if (*iv_slotRedefine != (void *) &iv_l1Redefine) {
        InterlockedIncrement(&iv_tamper);
        if (iv_writable(iv_slotRedefine, 1)) {
            *iv_slotRedefine = (void *) &iv_l1Redefine;
            iv_readonly(iv_slotRedefine, 1);
            fixed++;
        }
    }
    if (*iv_slotRetransform != (void *) &iv_l1Retransform) {
        InterlockedIncrement(&iv_tamper);
        if (iv_writable(iv_slotRetransform, 1)) {
            *iv_slotRetransform = (void *) &iv_l1Retransform;
            iv_readonly(iv_slotRetransform, 1);
            fixed++;
        }
    }
    if (iv_l4RedefineHooked && !iv_entryLooksHooked(iv_wrapRedefineOrig)) {
        InterlockedIncrement(&iv_tamper);
        if (MH_EnableHook(iv_wrapRedefineOrig) == MH_OK) {
            fixed++;
        }
    }
    if (iv_l4RetransformHooked && !iv_entryLooksHooked(iv_wrapRetransformOrig)) {
        InterlockedIncrement(&iv_tamper);
        if (MH_EnableHook(iv_wrapRetransformOrig) == MH_OK) {
            fixed++;
        }
    }
    if (iv_l2RedefineHooked && !iv_entryLooksHooked(iv_memberRedefine)) {
        InterlockedIncrement(&iv_tamper);
        if (MH_EnableHook(iv_memberRedefine) == MH_OK) {
            fixed++;
        }
    }
    if (iv_l2RetransformHooked && !iv_entryLooksHooked(iv_memberRetransform)) {
        InterlockedIncrement(&iv_tamper);
        if (MH_EnableHook(iv_memberRetransform) == MH_OK) {
            fixed++;
        }
    }
    if (iv_sealed) {
        for (i = 0; i < IV_SLOT_COUNT; i++) {
            if (!iv_stubbed[i] || *iv_addr[i] == (void *) &iv_deny) {
                continue;
            }
            InterlockedIncrement(&iv_tamper);
            if (iv_writable(iv_addr[i], 1)) {
                *iv_addr[i] = (void *) &iv_deny;
                iv_readonly(iv_addr[i], 1);
                fixed++;
            }
        }
    }
    return fixed;
}



JNIEXPORT void JNICALL
Java_com_yuan_intercept_agent_NativeLock_enterOwn0(JNIEnv *env, jclass klass) {
    (void) env;
    (void) klass;
    iv_ownSet(iv_ownGet() + 1);
}

JNIEXPORT void JNICALL
Java_com_yuan_intercept_agent_NativeLock_exitOwn0(JNIEnv *env, jclass klass) {
    (void) env;
    (void) klass;
    if (iv_ownGet() > 0) {
        iv_ownSet(iv_ownGet() - 1);
    }
}


JNIEXPORT jlongArray JNICALL
Java_com_yuan_intercept_agent_NativeLock_stats(JNIEnv *env, jclass klass) {
    jlongArray result = (*env)->NewLongArray(env, 17);
    jlong values[17];

    (void) klass;

    if (result == NULL) {
        return NULL;
    }
    values[0] = (jlong) iv_installed;
    values[1] = (jlong) iv_blockedRedefine;
    values[2] = (jlong) iv_blockedRetransform;
    values[3] = (jlong) iv_deniedCalls;
    values[4] = (jlong) iv_ownCalls;
    values[5] = (jlong) iv_tamper;
    values[6] = (jlong) iv_stubCount;
    values[7] = (jlong) iv_layers;
    values[8] = (jlong) iv_l4RedefineHooked;
    values[9] = (jlong) iv_l4RetransformHooked;
    values[10] = (jlong) iv_l2RedefineHooked;
    values[11] = (jlong) iv_l2RetransformHooked;
    values[12] = (jlong) iv_l1Hits;
    values[13] = (jlong) iv_l4Hits;
    values[14] = (jlong) iv_l2Hits;
    values[15] = (jlong) iv_ownPass;
    values[16] = (jlong) iv_lastOwn;
    (*env)->SetLongArrayRegion(env, result, 0, 17, values);
    return result;
}

JNIEXPORT jint JNICALL
Java_com_yuan_intercept_agent_NativeLock_slotCount(JNIEnv *env, jclass klass) {
    (void) env;
    (void) klass;
    return IV_SLOT_COUNT;
}

JNIEXPORT jint JNICALL
Java_com_yuan_intercept_agent_NativeLock_legacyEntryPresent(JNIEnv *env, jclass klass) {
    HMODULE jvm;

    (void) env;
    (void) klass;

    jvm = GetModuleHandleW(L"jvm.dll");
    if (jvm == NULL) {
        return -1;
    }
    return GetProcAddress(jvm, "JVM_RedefineClasses") != NULL ? 1 : 0;
}

BOOL WINAPI DllMain(HINSTANCE instance, DWORD reason, LPVOID reserved) {
    (void) instance;
    (void) reserved;
    if (reason == DLL_PROCESS_DETACH) {
        iv_installed = 0;
    }
    return TRUE;
}
