// SPDX-License-Identifier: GPL-3.0-or-later
// SPDX-FileCopyrightText: 2026 Peanuts Native contributors
// JNI bridge for dev.peanuts.eden.EdenRoomService (libnxeden.so).
#include "eden_host.h"
#include "eden_lobby.h"
#include "../peanuts_local.h"
#include <jni.h>
#include <pthread.h>
#include <stdlib.h>
#include <string.h>

static JavaVM *g_vm;
static pthread_mutex_t g_jni_mu = PTHREAD_MUTEX_INITIALIZER;
static pthread_mutex_t g_host_mu = PTHREAD_MUTEX_INITIALIZER;
static eden_lobby *g_lobby;
static eden_host *g_host;
static jobject g_cb_obj;
static jmethodID g_cb_mid;

static void on_lobby_event(void *user, uint64_t ver) {
    (void)user;
    if (!g_vm) return;
    JNIEnv *env = NULL;
    int det = 0;
    if ((*g_vm)->GetEnv(g_vm, (void **)&env, JNI_VERSION_1_6) == JNI_EDETACHED) {
        if ((*g_vm)->AttachCurrentThread(g_vm, &env, NULL) != JNI_OK) return;
        det = 1;
    }
    if (env) {
        jobject obj = NULL; jmethodID mid = NULL;
        pthread_mutex_lock(&g_jni_mu);
        if (g_cb_obj && g_cb_mid) { obj = (*env)->NewLocalRef(env, g_cb_obj); mid = g_cb_mid; }
        pthread_mutex_unlock(&g_jni_mu);
        if (obj && mid) {
            (*env)->CallVoidMethod(env, obj, mid, (jlong)ver);
            (*env)->ExceptionClear(env);
            (*env)->DeleteLocalRef(env, obj);
        }
    }
    if (det) (*g_vm)->DetachCurrentThread(g_vm);
}

JNIEXPORT jint JNICALL JNI_OnLoad(JavaVM *vm, void *reserved) {
    (void)reserved;
    g_vm = vm;
    return JNI_VERSION_1_6;
}

static void clean_utf8(char *dst, size_t cap, const char *src) {
    if (!cap) return;
    size_t i = 0, j = 0;
    for (; src && src[i] && j + 1 < cap; i++) {
        uint8_t b = (uint8_t)src[i];
        dst[j++] = (b == '\t' || b == '\r' || b == '\n') ? ' ' : (char)b;
    }
    if (src && src[i] && ((uint8_t)src[i] & 0xC0) == 0x80) {
        while (j > 0 && ((uint8_t)dst[j - 1] & 0xC0) == 0x80) j--;
        if (j > 0 && (uint8_t)dst[j - 1] >= 0xC0) j--;
    }
    dst[j] = 0;
}

JNIEXPORT void JNICALL Java_dev_peanuts_eden_EdenLobbyNative_init(JNIEnv *env, jclass cls, jobject listener) {
    (void)cls;
    pthread_mutex_lock(&g_jni_mu);
    if (g_cb_obj) { (*env)->DeleteGlobalRef(env, g_cb_obj); g_cb_obj = NULL; g_cb_mid = NULL; }
    if (listener) {
        jclass lc = (*env)->GetObjectClass(env, listener);
        g_cb_mid = lc ? (*env)->GetMethodID(env, lc, "onLobbyChanged", "(J)V") : NULL;
        if (lc) (*env)->DeleteLocalRef(env, lc);
        if (g_cb_mid) g_cb_obj = (*env)->NewGlobalRef(env, listener);
    }
    if (!g_lobby) g_lobby = eden_lobby_create(on_lobby_event, NULL);
    pthread_mutex_unlock(&g_jni_mu);
}

JNIEXPORT jint JNICALL Java_dev_peanuts_eden_EdenLobbyNative_connect(
        JNIEnv *env, jclass cls, jstring jhost, jint port, jstring jnick, jstring jpass, jstring jipc) {
    (void)cls;
    if (!g_lobby || !jhost) return -1;
    const char *host = (*env)->GetStringUTFChars(env, jhost, NULL);
    const char *nick = jnick ? (*env)->GetStringUTFChars(env, jnick, NULL) : NULL;
    const char *pass = jpass ? (*env)->GetStringUTFChars(env, jpass, NULL) : NULL;
    const char *ipc = jipc ? (*env)->GetStringUTFChars(env, jipc, NULL) : NULL;
    int r = eden_lobby_connect(g_lobby, host, (uint16_t)port, nick, pass, ipc);
    if (host) (*env)->ReleaseStringUTFChars(env, jhost, host);
    if (nick) (*env)->ReleaseStringUTFChars(env, jnick, nick);
    if (pass) (*env)->ReleaseStringUTFChars(env, jpass, pass);
    if (ipc) (*env)->ReleaseStringUTFChars(env, jipc, ipc);
    return r;
}

JNIEXPORT void JNICALL Java_dev_peanuts_eden_EdenLobbyNative_disconnect(JNIEnv *env, jclass cls) {
    (void)env; (void)cls;
    if (g_lobby) eden_lobby_disconnect(g_lobby);
}

JNIEXPORT void JNICALL Java_dev_peanuts_eden_EdenLobbyNative_setGame(JNIEnv *env, jclass cls, jstring jname, jlong titleId, jstring jver) {
    (void)cls;
    if (!g_lobby) return;
    const char *name = jname ? (*env)->GetStringUTFChars(env, jname, NULL) : "";
    const char *ver = jver ? (*env)->GetStringUTFChars(env, jver, NULL) : "";
    eden_lobby_set_game(g_lobby, name, (uint64_t)titleId, ver);
    if (jname && name) (*env)->ReleaseStringUTFChars(env, jname, name);
    if (jver && ver) (*env)->ReleaseStringUTFChars(env, jver, ver);
}

JNIEXPORT jint JNICALL Java_dev_peanuts_eden_EdenLobbyNative_sendChat(JNIEnv *env, jclass cls, jstring jtext) {
    (void)cls;
    if (!g_lobby || !jtext) return -1;
    const char *text = (*env)->GetStringUTFChars(env, jtext, NULL);
    int r = eden_lobby_send_chat(g_lobby, text);
    if (text) (*env)->ReleaseStringUTFChars(env, jtext, text);
    return r;
}

JNIEXPORT void JNICALL Java_dev_peanuts_eden_EdenLobbyNative_setPingGen(JNIEnv *env, jclass cls, jlong gen) {
    (void)env; (void)cls;
    eden_lobby_ping_set_gen((uint64_t)gen);
}

JNIEXPORT jint JNICALL Java_dev_peanuts_eden_EdenLobbyNative_ping(
        JNIEnv *env, jclass cls, jstring jhost, jint port, jint timeoutMs, jlong gen) {
    (void)cls;
    if (!jhost || port <= 0 || port > 65535 || timeoutMs <= 0) return -1;
    const char *host = (*env)->GetStringUTFChars(env, jhost, NULL);
    int r = host ? eden_lobby_ping(host, (uint16_t)port, (int)timeoutMs, (uint64_t)gen) : -1;
    if (host) (*env)->ReleaseStringUTFChars(env, jhost, host);
    return r;
}

static const char FALLBACK_SNAP[] = "H\t0\t0\t\t\t0\t\t\t\t-1\n";

JNIEXPORT jstring JNICALL Java_dev_peanuts_eden_EdenLobbyNative_snapshot(JNIEnv *env, jclass cls) {
    (void)cls;
    if (!g_lobby) return (*env)->NewStringUTF(env, FALLBACK_SNAP);
    eden_lobby_snapshot_t *s = malloc(sizeof *s);
    if (!s) return (*env)->NewStringUTF(env, FALLBACK_SNAP);
    eden_lobby_snapshot(g_lobby, s);

    size_t cap = 4096 + (size_t)s->nmembers * 360 + (size_t)s->nchat * 600;
    char *out = malloc(cap);
    if (!out) { free(s); return (*env)->NewStringUTF(env, FALLBACK_SNAP); }

    char rname[128], err[192], host[256], nick[24];
    clean_utf8(rname, sizeof rname, s->room_name);
    clean_utf8(err, sizeof err, s->error);
    clean_utf8(host, sizeof host, s->host_addr);
    clean_utf8(nick, sizeof nick, s->nick);

    int pos = snprintf(out, cap, "H\t%d\t%u\t%s\t%s\t%llu\t%s:%u\t%s\t%u.%u.%u.%u\t%d\n",
                       s->state, (unsigned)s->slots, rname, err, (unsigned long long)s->version,
                       host, (unsigned)s->port, nick,
                       s->fake_ip[0], s->fake_ip[1], s->fake_ip[2], s->fake_ip[3], s->rtt_ms);

    for (int i = 0; i < s->nmembers && pos > 0 && (size_t)pos + 340 < cap; i++) {
        char mn[24], mg[128], mv[32];
        clean_utf8(mn, sizeof mn, s->members[i].nick);
        clean_utf8(mg, sizeof mg, s->members[i].game_name);
        clean_utf8(mv, sizeof mv, s->members[i].game_version);
        int w = snprintf(out + pos, cap - (size_t)pos, "M\t%s\t%u.%u.%u.%u\t%s\t%016llx\t%s\n",
                         mn, s->members[i].fake_ip[0], s->members[i].fake_ip[1],
                         s->members[i].fake_ip[2], s->members[i].fake_ip[3],
                         mg, (unsigned long long)s->members[i].game_id, mv);
        if (w > 0 && (size_t)w < cap - (size_t)pos) pos += w;
    }
    for (int i = 0; i < s->nchat && pos > 0 && (size_t)pos + 600 < cap; i++) {
        char cs[24], ct[512];
        clean_utf8(cs, sizeof cs, s->chat[i].sender);
        clean_utf8(ct, sizeof ct, s->chat[i].text);
        int w = snprintf(out + pos, cap - (size_t)pos, "C\t%llu\t%d\t%s\t%s\t%lld\n",
                         (unsigned long long)s->chat[i].id, s->chat[i].is_system, cs, ct,
                         (long long)s->chat[i].ts_sec);
        if (w > 0 && (size_t)w < cap - (size_t)pos) pos += w;
    }

    size_t bytes = pos > 0 ? (size_t)pos : 0;
    size_t ucap = bytes + 1;
    jchar *u = malloc(ucap * sizeof *u);
    if (!u) { free(out); free(s); return (*env)->NewStringUTF(env, FALLBACK_SNAP); }
    size_t ulen = pn_local_utf16(out, u, ucap);
    jstring js = (*env)->NewString(env, u, (jsize)ulen);
    free(u);
    free(out);
    free(s);
    return js;
}

JNIEXPORT jstring JNICALL Java_dev_peanuts_eden_EdenLobbyNative_hostStart(
        JNIEnv *env, jclass cls, jstring jname, jint port, jint slots, jstring jpass) {
    (void)cls;
    if (port < 1 || port > 65535) return (*env)->NewStringUTF(env, "Port must be between 1 and 65535.");
    const char *name = jname ? (*env)->GetStringUTFChars(env, jname, NULL) : "";
    const char *pass = jpass ? (*env)->GetStringUTFChars(env, jpass, NULL) : "";
    char err[160] = {0};

    pthread_mutex_lock(&g_host_mu);
    if (g_host) { eden_host_destroy(g_host); g_host = NULL; }
    g_host = eden_host_create(name, (uint16_t)port, (int)slots, pass, err, sizeof err);
    int ok = g_host != NULL;
    pthread_mutex_unlock(&g_host_mu);

    if (jname && name) (*env)->ReleaseStringUTFChars(env, jname, name);
    if (jpass && pass) (*env)->ReleaseStringUTFChars(env, jpass, pass);
    return ok ? NULL : (*env)->NewStringUTF(env, err[0] ? err : "Could not start room server.");
}

JNIEXPORT void JNICALL Java_dev_peanuts_eden_EdenLobbyNative_hostStop(JNIEnv *env, jclass cls) {
    (void)env; (void)cls;
    pthread_mutex_lock(&g_host_mu);
    eden_host *old = g_host;
    g_host = NULL;
    pthread_mutex_unlock(&g_host_mu);
    if (old) eden_host_destroy(old);
}

JNIEXPORT jint JNICALL Java_dev_peanuts_eden_EdenLobbyNative_hostKick(JNIEnv *env, jclass cls, jstring jnick) {
    (void)cls;
    if (!jnick) return -1;
    const char *nick = (*env)->GetStringUTFChars(env, jnick, NULL);
    pthread_mutex_lock(&g_host_mu);
    int r = (g_host && nick) ? eden_host_kick(g_host, nick) : -1;
    pthread_mutex_unlock(&g_host_mu);
    if (nick) (*env)->ReleaseStringUTFChars(env, jnick, nick);
    return r;
}

JNIEXPORT jint JNICALL Java_dev_peanuts_eden_EdenLobbyNative_hostBan(JNIEnv *env, jclass cls, jstring jnick) {
    (void)cls;
    if (!jnick) return -1;
    const char *nick = (*env)->GetStringUTFChars(env, jnick, NULL);
    pthread_mutex_lock(&g_host_mu);
    int r = (g_host && nick) ? eden_host_ban(g_host, nick) : -1;
    pthread_mutex_unlock(&g_host_mu);
    if (nick) (*env)->ReleaseStringUTFChars(env, jnick, nick);
    return r;
}

JNIEXPORT jint JNICALL Java_dev_peanuts_eden_EdenLobbyNative_hostUnban(JNIEnv *env, jclass cls, jstring jip) {
    (void)cls;
    if (!jip) return -1;
    const char *ip = (*env)->GetStringUTFChars(env, jip, NULL);
    pthread_mutex_lock(&g_host_mu);
    int r = (g_host && ip) ? eden_host_unban(g_host, ip) : -1;
    pthread_mutex_unlock(&g_host_mu);
    if (ip) (*env)->ReleaseStringUTFChars(env, jip, ip);
    return r;
}

JNIEXPORT void JNICALL Java_dev_peanuts_eden_EdenLobbyNative_hostClearBans(JNIEnv *env, jclass cls) {
    (void)env; (void)cls;
    pthread_mutex_lock(&g_host_mu);
    if (g_host) eden_host_clear_bans(g_host);
    pthread_mutex_unlock(&g_host_mu);
}

JNIEXPORT jobjectArray JNICALL Java_dev_peanuts_eden_EdenLobbyNative_hostBanList(JNIEnv *env, jclass cls) {
    (void)cls;
    char ips[EDEN_HOST_MAX_BANS][16];
    pthread_mutex_lock(&g_host_mu);
    int n = g_host ? eden_host_ban_list(g_host, ips, EDEN_HOST_MAX_BANS) : 0;
    pthread_mutex_unlock(&g_host_mu);
    jclass sc = (*env)->FindClass(env, "java/lang/String");
    if (!sc) return NULL;
    jobjectArray arr = (*env)->NewObjectArray(env, n, sc, NULL);
    if (arr) {
        for (int i = 0; i < n; i++) {
            jstring s = (*env)->NewStringUTF(env, ips[i]);
            if (s) {
                (*env)->SetObjectArrayElement(env, arr, i, s);
                (*env)->DeleteLocalRef(env, s);
            }
        }
    }
    (*env)->DeleteLocalRef(env, sc);
    return arr;
}
