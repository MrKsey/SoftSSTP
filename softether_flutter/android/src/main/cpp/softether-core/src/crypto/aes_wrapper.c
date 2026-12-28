#include "softether_crypto.h"
#include <openssl/aes.h>
#include <openssl/evp.h>
#include <openssl/hmac.h>
#include <openssl/rand.h>
#include <openssl/ssl.h>
#include <openssl/err.h>
#include <openssl/provider.h>
#include <openssl/pem.h>
#include <openssl/x509.h>
#include <openssl/x509v3.h>
#include <string.h>
#include <errno.h>
#include <stdlib.h>
#include <unistd.h>
#include <time.h>
#include <stdarg.h>
#include <stdio.h>
#include <pthread.h>
#include <dirent.h>
#include <limits.h>
#include <sys/socket.h>
#include <sys/stat.h>
#include <sys/time.h>
#include <arpa/inet.h>
#include <fcntl.h>
#include <poll.h>
#include <android/log.h>

#define TAG "SoftEtherCrypto"
#define LOGD(...) __android_log_print(ANDROID_LOG_DEBUG, TAG, __VA_ARGS__)
#define LOGW(...) __android_log_print(ANDROID_LOG_WARN, TAG, __VA_ARGS__)
#define LOGE(...) __android_log_print(ANDROID_LOG_ERROR, TAG, __VA_ARGS__)

// Upper bounds for the TLS handshake. The handshake runs while holding
// g_tls_use_lock, so a handshake that stalls on a silent peer freezes every
// read/write on the primary connection (the receive path issues keepalives via
// ssl_write under that same global lock) — which killed sessions ~35 s after
// CONNECTED. The socket timeout makes SSL_do_handshake return on its own; the
// wall-clock deadline bounds the retry loop even if a syscall does not honor it.
#define HANDSHAKE_SOCKET_TIMEOUT_MS 10000
#define HANDSHAKE_DEADLINE_MS       15000

// Per-packet trace logging (Phase 13A) — compiled out unless SE_TRACE_PACKETS.
#ifdef SE_TRACE_PACKETS
#define LOGT(...) __android_log_print(ANDROID_LOG_DEBUG, TAG, __VA_ARGS__)
#else
#define LOGT(...) ((void)0)
#endif

// AES context structure
struct aes_context {
    EVP_CIPHER_CTX* encrypt_ctx;
    EVP_CIPHER_CTX* decrypt_ctx;
    int mode;
    uint8_t key[32];
    size_t key_len;
    uint8_t iv[16];
};

// SSL context structure
struct ssl_context {
    SSL_CTX* ctx;
    SSL* ssl;
    BIO* bio;
    int connected;
    int verify_peer;
    int verify_host;
    char sni[256];
};

// TLS object lifetime guard. Taken SHARED by ssl_read/ssl_write/ssl_shutdown
// and EXCLUSIVE by ssl_destroy, so a context can never be freed while another
// thread is inside an SSL_* call on it. It is a *lifetime* lock only: it is
// never held exclusively across a blocking I/O call and never used for
// cross-link mutual exclusion. Same-SSL-object I/O is already serialized by the
// caller's per-link io_mutex (packet_handler.c), so a process-global lock held
// across a blocking SSL_read/SSL_write (up to SO_RCVTIMEO) only made one link's
// stalled I/O freeze every other link — which is exactly what broke "2 TCP +
// SSL" sessions while "1 TCP + SSL" and "2 TCP, no SSL" worked.
static pthread_rwlock_t g_tls_use_lock = PTHREAD_RWLOCK_INITIALIZER;

// Serialize the short, non-blocking OpenSSL calls that touch the process-global
// provider/namemap registry: library init, SSL_CTX/SSL creation and
// destruction, digests and RAND. Creation/teardown-time mutex only — it is
// never held across an SSL_read/SSL_write network wait, so it cannot serialize
// the data path across links.
static pthread_mutex_t g_openssl_lock = PTHREAD_MUTEX_INITIALIZER;

// Per-connection SSL_CTX (Phase 16): sharing one CTX across connections with
// concurrent I/O corrupted TLS digest state (scudo aborts in EVP_MD_CTX_free).
// Library init stays global/once; each connection creates its own CTX under a
// creation-only mutex (serializes OpenSSL init without serializing I/O).
static pthread_mutex_t g_ssl_ctx_create_lock = PTHREAD_MUTEX_INITIALIZER;

// Phase 17: OpenSSL 3.x needs explicit provider pre-loading.
// Use pthread_once so ssl_init_library() is safe to call from ANY context
// (not just ssl_create_client under g_ssl_ctx_create_lock).  This prevents
// the lazy-load race when NAT-T/R-UDP transport threads call sha1_hash()
// before any ssl_create_client() has run, while a TCP transport thread
// simultaneously triggers provider loading via EVP_DigestInit_ex.
static pthread_once_t g_ssl_init_once = PTHREAD_ONCE_INIT;

static void ssl_init_library_do(void) {
    OPENSSL_init_ssl(OPENSSL_INIT_ADD_ALL_CIPHERS |
                     OPENSSL_INIT_ADD_ALL_DIGESTS |
                     OPENSSL_INIT_NO_LOAD_CONFIG, NULL);

    OSSL_PROVIDER *prov_default = OSSL_PROVIDER_load(NULL, "default");
    if (prov_default == NULL) {
        LOGE("Failed to load OpenSSL default provider");
    }
    OSSL_PROVIDER *prov_legacy = OSSL_PROVIDER_load(NULL, "legacy");
    if (prov_legacy == NULL) {
        LOGD("Legacy provider not available (non-fatal)");
    }

    LOGD("OpenSSL library initialized (providers: default=%s, legacy=%s)",
         prov_default ? "loaded" : "FAILED",
         prov_legacy ? "loaded" : "unavailable");
}

static void ssl_init_library(void) {
    pthread_once(&g_ssl_init_once, ssl_init_library_do);
}

// Read one PEM certificate file and add it to the X509 store.
//
// OpenSSL here is built with `no-stdio` (see build-openssl-android.sh), which
// turns BIO_new_file() into a stub that always returns NULL. Reading the file
// with plain stdio and parsing it through a memory BIO keeps certificate
// loading working with that build.
static int ssl_load_ca_file(X509_STORE* store, const char* path) {
    FILE* f = fopen(path, "rb");
    if (f == NULL) return 0;

    if (fseek(f, 0, SEEK_END) != 0) {
        fclose(f);
        return 0;
    }
    long size = ftell(f);
    if (size <= 0 || size > 1024 * 1024) {
        fclose(f);
        return 0;
    }
    if (fseek(f, 0, SEEK_SET) != 0) {
        fclose(f);
        return 0;
    }

    unsigned char* data = (unsigned char*)malloc((size_t)size);
    if (data == NULL) {
        fclose(f);
        return 0;
    }
    size_t n = fread(data, 1, (size_t)size, f);
    fclose(f);
    if (n == 0) {
        free(data);
        return 0;
    }

    BIO* bio = BIO_new_mem_buf(data, (int)n);
    if (bio == NULL) {
        free(data);
        ERR_clear_error();
        return 0;
    }
    X509* cert = PEM_read_bio_X509(bio, NULL, NULL, NULL);
    BIO_free(bio);
    free(data);
    if (cert == NULL) {
        ERR_clear_error();
        return 0;
    }

    int added = X509_STORE_add_cert(store, cert) == 1;
    if (!added) {
        // Duplicate roots across directories are harmless.
        ERR_clear_error();
    }
    X509_free(cert);
    return added ? 1 : 0;
}

// Add every PEM certificate in [dir] to the X509 store. Android keeps its
// system roots as individual PEM files (named by subject hash) under
// /system/etc/security/cacerts (older releases) and
// /apex/com.android.conscrypt/cacerts (Android 14+).
static int ssl_load_ca_dir(X509_STORE* store, const char* dir) {
    DIR* d = opendir(dir);
    if (d == NULL) return 0;

    int loaded = 0;
    struct dirent* entry;
    char path[PATH_MAX];
    while ((entry = readdir(d)) != NULL) {
        if (entry->d_name[0] == '.') continue;
        int n = snprintf(path, sizeof(path), "%s/%s", dir, entry->d_name);
        if (n <= 0 || (size_t)n >= sizeof(path)) continue;
        struct stat st;
        if (stat(path, &st) != 0 || !S_ISREG(st.st_mode)) continue;

        if (ssl_load_ca_file(store, path)) {
            loaded++;
        }
    }
    closedir(d);
    return loaded;
}

// Load Android's system trust store into the client CTX.
static void ssl_load_android_ca_certs(SSL_CTX* c) {
    X509_STORE* store = SSL_CTX_get_cert_store(c);
    if (store == NULL) return;

    static const char* const dirs[] = {
        "/apex/com.android.conscrypt/cacerts",
        "/system/etc/security/cacerts",
        "/system/etc/security/cacerts_google",
        "/apex/com.android.runtime/etc/security/cacerts",
    };
    int total = 0;
    for (size_t i = 0; i < sizeof(dirs) / sizeof(dirs[0]); i++) {
        total += ssl_load_ca_dir(store, dirs[i]);
    }
    if (total > 0) {
        LOGD("Loaded %d system CA certificate(s) for verification", total);
    } else {
        LOGW("No system CA certificates found for verification");
    }
}

// Apply the connection options every client CTX needs.
static void ssl_configure_client_ctx(SSL_CTX* c, const ssl_client_options_t* options) {
    // TLS version selection. AUTO offers the full TLS 1.0-1.3 range so OpenSSL
    // can negotiate the highest version the server accepts (VPN Gate selects
    // TLS 1.2 from that list). Explicit selections pin a single version.
    int min_version = TLS1_VERSION;
    int max_version = TLS1_3_VERSION;
    switch (options->tls_version) {
        case SSL_TLS_VERSION_1_0:
            min_version = TLS1_VERSION;
            max_version = TLS1_VERSION;
            break;
        case SSL_TLS_VERSION_1_1:
            min_version = TLS1_1_VERSION;
            max_version = TLS1_1_VERSION;
            break;
        case SSL_TLS_VERSION_1_2:
            min_version = TLS1_2_VERSION;
            max_version = TLS1_2_VERSION;
            break;
        case SSL_TLS_VERSION_1_3:
            min_version = TLS1_3_VERSION;
            max_version = TLS1_3_VERSION;
            break;
        case SSL_TLS_VERSION_AUTO:
        default:
            min_version = TLS1_VERSION;
            max_version = TLS1_3_VERSION;
            break;
    }
    SSL_CTX_set_min_proto_version(c, min_version);
    SSL_CTX_set_max_proto_version(c, max_version);
    // Old SoftEther servers and VPN Gate still use TLS 1.0-1.2 cipher suites;
    // allow them when a legacy range/version is selected.
    if (min_version < TLS1_2_VERSION || max_version < TLS1_2_VERSION) {
        SSL_CTX_set_security_level(c, 0);
    }

    // Auto-retry for renegotiation transparency
    SSL_CTX_set_mode(c, SSL_MODE_AUTO_RETRY);

    // Verification is opt-in: public VPN Gate servers commonly use
    // self-signed certificates, so the default stays trust-all. verify_host is
    // applied per SSL object in ssl_connect().
    SSL_CTX_set_verify(c, options->verify_peer ? SSL_VERIFY_PEER : SSL_VERIFY_NONE, NULL);
}

aes_context_t* aes_create(int mode, const uint8_t* key, size_t key_len, 
                          const uint8_t* iv, size_t iv_len) {
    ssl_init_library();

    if (key == NULL || (key_len != 16 && key_len != 24 && key_len != 32)) {
        LOGE("Invalid key parameters");
        return NULL;
    }
    
    aes_context_t* ctx = (aes_context_t*)calloc(1, sizeof(aes_context_t));
    if (ctx == NULL) {
        LOGE("Failed to allocate AES context");
        return NULL;
    }
    
    ctx->encrypt_ctx = EVP_CIPHER_CTX_new();
    ctx->decrypt_ctx = EVP_CIPHER_CTX_new();
    
    if (ctx->encrypt_ctx == NULL || ctx->decrypt_ctx == NULL) {
        LOGE("Failed to create EVP contexts");
        aes_destroy(ctx);
        return NULL;
    }
    
    ctx->mode = mode;
    ctx->key_len = key_len;
    memcpy(ctx->key, key, key_len);
    
    if (iv != NULL && iv_len > 0) {
        size_t copy_len = iv_len < 16 ? iv_len : 16;
        memcpy(ctx->iv, iv, copy_len);
    }
    
    const EVP_CIPHER* cipher;
    if (mode == AES_MODE_CBC) {
        switch (key_len) {
            case 16: cipher = EVP_aes_128_cbc(); break;
            case 24: cipher = EVP_aes_192_cbc(); break;
            case 32: cipher = EVP_aes_256_cbc(); break;
            default: cipher = EVP_aes_256_cbc();
        }
    } else {
        switch (key_len) {
            case 16: cipher = EVP_aes_128_gcm(); break;
            case 24: cipher = EVP_aes_192_gcm(); break;
            case 32: cipher = EVP_aes_256_gcm(); break;
            default: cipher = EVP_aes_256_gcm();
        }
    }
    
    if (EVP_EncryptInit_ex(ctx->encrypt_ctx, cipher, NULL, key, iv) != 1) {
        LOGE("Failed to initialize encryption context");
        aes_destroy(ctx);
        return NULL;
    }
    
    if (EVP_DecryptInit_ex(ctx->decrypt_ctx, cipher, NULL, key, iv) != 1) {
        LOGE("Failed to initialize decryption context");
        aes_destroy(ctx);
        return NULL;
    }
    
    LOGD("AES context created: mode=%d, key_len=%zu", mode, key_len);
    return ctx;
}

void aes_destroy(aes_context_t* ctx) {
    if (ctx == NULL) {
        return;
    }
    
    if (ctx->encrypt_ctx) {
        EVP_CIPHER_CTX_free(ctx->encrypt_ctx);
    }
    if (ctx->decrypt_ctx) {
        EVP_CIPHER_CTX_free(ctx->decrypt_ctx);
    }
    
    // Clear sensitive data
    memset(ctx, 0, sizeof(aes_context_t));
    free(ctx);
}

int aes_encrypt(aes_context_t* ctx, const uint8_t* plaintext, size_t plaintext_len,
                uint8_t* ciphertext, size_t* ciphertext_len) {
    if (ctx == NULL || ctx->encrypt_ctx == NULL) {
        LOGE("Invalid AES context");
        return -1;
    }
    
    int len;
    int ciphertext_len_int = 0;
    
    if (EVP_EncryptInit_ex(ctx->encrypt_ctx, NULL, NULL, NULL, NULL) != 1) {
        LOGE("Failed to reinitialize encryption");
        return -1;
    }
    
    if (EVP_EncryptUpdate(ctx->encrypt_ctx, ciphertext, &len, plaintext, (int)plaintext_len) != 1) {
        LOGE("Encryption update failed");
        return -1;
    }
    ciphertext_len_int = len;
    
    if (EVP_EncryptFinal_ex(ctx->encrypt_ctx, ciphertext + len, &len) != 1) {
        LOGE("Encryption final failed");
        return -1;
    }
    ciphertext_len_int += len;
    
    *ciphertext_len = (size_t)ciphertext_len_int;
    return 0;
}

int aes_decrypt(aes_context_t* ctx, const uint8_t* ciphertext, size_t ciphertext_len,
                uint8_t* plaintext, size_t* plaintext_len) {
    if (ctx == NULL || ctx->decrypt_ctx == NULL) {
        LOGE("Invalid AES context");
        return -1;
    }
    
    int len;
    int plaintext_len_int = 0;
    
    if (EVP_DecryptInit_ex(ctx->decrypt_ctx, NULL, NULL, NULL, NULL) != 1) {
        LOGE("Failed to reinitialize decryption");
        return -1;
    }
    
    if (EVP_DecryptUpdate(ctx->decrypt_ctx, plaintext, &len, ciphertext, (int)ciphertext_len) != 1) {
        LOGE("Decryption update failed");
        return -1;
    }
    plaintext_len_int = len;
    
    if (EVP_DecryptFinal_ex(ctx->decrypt_ctx, plaintext + len, &len) != 1) {
        LOGE("Decryption final failed");
        return -1;
    }
    plaintext_len_int += len;
    
    *plaintext_len = (size_t)plaintext_len_int;
    return 0;
}

void sha256_hash(const uint8_t* data, size_t data_len, uint8_t* hash) {
    if (data == NULL || hash == NULL) {
        return;
    }
    ssl_init_library();
    
    pthread_mutex_lock(&g_openssl_lock);

    EVP_MD_CTX* ctx = EVP_MD_CTX_new();
    if (ctx == NULL) {
        LOGE("Failed to create MD context");
        pthread_mutex_unlock(&g_openssl_lock);
        return;
    }
    
    if (EVP_DigestInit_ex(ctx, EVP_sha256(), NULL) != 1) {
        LOGE("Failed to initialize SHA256");
        EVP_MD_CTX_free(ctx);
        pthread_mutex_unlock(&g_openssl_lock);
        return;
    }
    
    if (EVP_DigestUpdate(ctx, data, data_len) != 1) {
        LOGE("SHA256 update failed");
        EVP_MD_CTX_free(ctx);
        pthread_mutex_unlock(&g_openssl_lock);
        return;
    }
    
    unsigned int hash_len = 32;
    if (EVP_DigestFinal_ex(ctx, hash, &hash_len) != 1) {
        LOGE("SHA256 final failed");
    }
    
    EVP_MD_CTX_free(ctx);
    pthread_mutex_unlock(&g_openssl_lock);
}

void rc4_crypt(const uint8_t* key, size_t key_len, uint8_t* data, size_t data_len) {
    if (key == NULL || key_len == 0 || data == NULL) {
        return;
    }

    uint8_t sbox[256];
    unsigned int i, j = 0;
    for (i = 0; i < 256; i++) {
        sbox[i] = (uint8_t)i;
    }
    for (i = 0; i < 256; i++) {
        j = (j + sbox[i] + key[i % key_len]) & 0xFF;
        uint8_t tmp = sbox[i];
        sbox[i] = sbox[j];
        sbox[j] = tmp;
    }

    i = 0;
    j = 0;
    for (size_t n = 0; n < data_len; n++) {
        i = (i + 1) & 0xFF;
        j = (j + sbox[i]) & 0xFF;
        uint8_t tmp = sbox[i];
        sbox[i] = sbox[j];
        sbox[j] = tmp;
        data[n] ^= sbox[(sbox[i] + sbox[j]) & 0xFF];
    }
}

void hmac_sha256(const uint8_t* key, size_t key_len,
                 const uint8_t* data, size_t data_len,
                 uint8_t* mac) {
    if (key == NULL || data == NULL || mac == NULL) {
        return;
    }
    ssl_init_library();
    
    unsigned int mac_len = 32;
    HMAC(EVP_sha256(), key, (int)key_len, data, data_len, mac, &mac_len);
}

int generate_random_bytes(uint8_t* buffer, size_t len) {
    if (buffer == NULL || len == 0) {
        return -1;
    }
    ssl_init_library();

    pthread_mutex_lock(&g_openssl_lock);
    int rc = RAND_bytes(buffer, (int)len);
    pthread_mutex_unlock(&g_openssl_lock);

    if (rc != 1) {
        LOGE("Failed to generate random bytes");
        return -1;
    }

    return 0;
}

ssl_context_t* ssl_create_client_ex(const ssl_client_options_t* options) {
    ssl_context_t* ctx = (ssl_context_t*)calloc(1, sizeof(ssl_context_t));
    if (ctx == NULL) {
        LOGE("Failed to allocate SSL context");
        return NULL;
    }

    ssl_client_options_t defaults;
    memset(&defaults, 0, sizeof(defaults));
    if (options == NULL) options = &defaults;

    // Library init once (thread-safe)
    pthread_mutex_lock(&g_ssl_ctx_create_lock);
    ssl_init_library();

    // Phase 16: per-connection SSL_CTX, created under the create-lock so
    // concurrent OpenSSL context init cannot race (the original RAND_DRBG
    // crash motivation), while I/O on separate CTXs stays fully parallel.
    SSL_CTX* c = SSL_CTX_new(TLS_client_method());
    if (c == NULL) {
        LOGE("Failed to create SSL context");
        pthread_mutex_unlock(&g_ssl_ctx_create_lock);
        free(ctx);
        return NULL;
    }
    ctx->verify_peer = options->verify_peer ? 1 : 0;
    ctx->verify_host = options->verify_host ? 1 : 0;
    if (options->sni != NULL && options->sni[0] != '\0') {
        snprintf(ctx->sni, sizeof(ctx->sni), "%s", options->sni);
    }
    if (ctx->verify_peer) {
        // Parsing the PEM roots touches OpenSSL's global decoder/provider
        // registries, so serialize it with the other global OpenSSL users.
        pthread_mutex_lock(&g_openssl_lock);
        ssl_load_android_ca_certs(c);
        if (options->ca_dir != NULL && options->ca_dir[0] != '\0') {
            X509_STORE* store = SSL_CTX_get_cert_store(c);
            if (store != NULL) {
                int imported = ssl_load_ca_dir(store, options->ca_dir);
                LOGD("Loaded %d imported CA certificate(s) from %s", imported, options->ca_dir);
            }
        }
        pthread_mutex_unlock(&g_openssl_lock);
    }
    ssl_configure_client_ctx(c, options);
    pthread_mutex_unlock(&g_ssl_ctx_create_lock);

    ctx->ctx = c;

    LOGD("SSL client context created (per-connection, verify=%d, verifyHost=%d, tlsVersion=%d, sni=%s)",
         ctx->verify_peer, ctx->verify_host, options->tls_version,
         ctx->sni[0] ? ctx->sni : "<host>");
    return ctx;
}

ssl_context_t* ssl_create_client(int verify_peer) {
    ssl_client_options_t options;
    memset(&options, 0, sizeof(options));
    options.verify_peer = verify_peer ? 1 : 0;
    // Legacy callers asked for chain + hostname when verify_peer was set.
    options.verify_host = verify_peer ? 1 : 0;
    options.tls_version = SSL_TLS_VERSION_AUTO;
    return ssl_create_client_ex(&options);
}

void ssl_destroy(ssl_context_t* ctx) {
    if (ctx == NULL) {
        return;
    }
    
    pthread_rwlock_wrlock(&g_tls_use_lock);
    // SSL_free/SSL_CTX_free release provider-cached EVP_MD/EVP_MAC refs from
    // the process-global provider store — the same registry every data-path
    // call serializes under g_openssl_lock. Holding only g_tls_use_lock here
    // lets the shared digest refcounts race with a concurrent SSL_read/write
    // or digest on another connection (scudo invalid-chunk in evp_md_free_int
    // inside SSL_CTX_free). Lock order stays g_tls_use_lock -> g_openssl_lock.
    pthread_mutex_lock(&g_openssl_lock);
    if (ctx->ssl) {
        SSL_free(ctx->ssl);
    }
    if (ctx->ctx) {
        SSL_CTX_free(ctx->ctx);
    }
    pthread_mutex_unlock(&g_openssl_lock);
    pthread_rwlock_unlock(&g_tls_use_lock);
    
    free(ctx);
}

// Last ssl_connect() failure on the calling thread. Thread-local so two
// concurrent handshakes (primary + additional connection) cannot overwrite each
// other's reason. Filled on every failure path of ssl_connect().
static __thread char g_tls_last_error[192] = "";
// X509_V_ERR_* code when the last handshake failed because the peer
// certificate did not verify; 0 otherwise. Used to fail fast instead of
// retrying the same server over the other transports.
static __thread int g_tls_last_verify_code = 0;

const char* ssl_last_error(void) {
    return g_tls_last_error;
}

int ssl_last_verify_error(void) {
    return g_tls_last_verify_code;
}

int ssl_last_verify_is_hostname(void) {
    return (g_tls_last_verify_code == X509_V_ERR_HOSTNAME_MISMATCH ||
            g_tls_last_verify_code == X509_V_ERR_IP_ADDRESS_MISMATCH) ? 1 : 0;
}

static void ssl_set_last_error(const char* fmt, ...) {
    va_list ap;
    va_start(ap, fmt);
    vsnprintf(g_tls_last_error, sizeof(g_tls_last_error), fmt, ap);
    va_end(ap);
}

int ssl_connect(ssl_context_t* ctx, int socket_fd, const char* hostname) {
    if (ctx == NULL || ctx->ctx == NULL) {
        LOGE("Invalid SSL context");
        ssl_set_last_error("no ssl ctx");
        return -1;
    }

    g_tls_last_error[0] = '\0';
    g_tls_last_verify_code = 0;

    pthread_rwlock_wrlock(&g_tls_use_lock);
    ctx->ssl = SSL_new(ctx->ctx);
    if (ctx->ssl == NULL) {
        LOGE("Failed to create SSL object");
        ssl_set_last_error("SSL_new failed");
        pthread_rwlock_unlock(&g_tls_use_lock);
        return -1;
    }

    // Set SNI hostname. A profile's Custom SNI overrides the connect host;
    // otherwise use the hostname passed to ssl_connect(). Domain names are
    // resolved before TLS in softether_protocol.c, so this may be an IP string;
    // VPNGate servers accept that.
    const char* sni_name = ctx->sni[0] ? ctx->sni : hostname;
    if (sni_name != NULL && sni_name[0] != '\0') {
        SSL_set_tlsext_host_name(ctx->ssl, sni_name);
    }

    // Hostname/IP verification is independent of chain verification. When the
    // chain is verified too, OpenSSL can perform the match as part of the
    // verify callback. With verify_peer off it is checked manually after the
    // handshake (see below), because SSL_VERIFY_NONE skips the callback.
    int verify_hostname = ctx->verify_host && hostname != NULL && hostname[0] != '\0';
    if (verify_hostname && ctx->verify_peer) {
        X509_VERIFY_PARAM* param = SSL_get0_param(ctx->ssl);
        struct in_addr ipv4;
        struct in6_addr ipv6;
        if (param != NULL) {
            if (inet_pton(AF_INET, hostname, &ipv4) == 1 ||
                inet_pton(AF_INET6, hostname, &ipv6) == 1) {
                X509_VERIFY_PARAM_set1_ip_asc(param, hostname);
            } else {
                SSL_set1_host(ctx->ssl, hostname);
            }
        }
    }

    // Attach socket to SSL
    if (SSL_set_fd(ctx->ssl, socket_fd) != 1) {
        LOGE("Failed to set SSL fd");
        ssl_set_last_error("SSL_set_fd failed");
        pthread_mutex_lock(&g_openssl_lock);
        SSL_free(ctx->ssl);
        pthread_mutex_unlock(&g_openssl_lock);
        ctx->ssl = NULL;
        pthread_rwlock_unlock(&g_tls_use_lock);
        return -1;
    }

    // Set connect state
    SSL_set_connect_state(ctx->ssl);
    pthread_rwlock_unlock(&g_tls_use_lock);

    // Keep a socket-level timeout too (the data phase overwrites it), but drive
    // the handshake itself in NON-BLOCKING mode: the blocking TLS I/O must happen
    // OUTSIDE g_tls_use_lock / g_openssl_lock. Otherwise a stalled handshake
    // (e.g. the background additional-connection handshake against a peer that
    // accepts TCP but never answers TLS) holds the global lock for the whole
    // socket timeout and freezes every send on the primary connection — that is
    // what killed sessions ~35 s after CONNECTED.
    {
        struct timeval hs_tv;
        hs_tv.tv_sec = HANDSHAKE_SOCKET_TIMEOUT_MS / 1000;
        hs_tv.tv_usec = (HANDSHAKE_SOCKET_TIMEOUT_MS % 1000) * 1000;
        setsockopt(socket_fd, SOL_SOCKET, SO_RCVTIMEO, &hs_tv, sizeof(hs_tv));
        setsockopt(socket_fd, SOL_SOCKET, SO_SNDTIMEO, &hs_tv, sizeof(hs_tv));
    }

    int orig_flags = fcntl(socket_fd, F_GETFL, 0);
    if (orig_flags >= 0) {
        fcntl(socket_fd, F_SETFL, orig_flags | O_NONBLOCK);
    }

    // Wall-clock deadline for the whole handshake.
    struct timespec hs_deadline;
    clock_gettime(CLOCK_MONOTONIC, &hs_deadline);
    hs_deadline.tv_sec += HANDSHAKE_DEADLINE_MS / 1000;
    hs_deadline.tv_nsec += (long)(HANDSHAKE_DEADLINE_MS % 1000) * 1000000L;
    if (hs_deadline.tv_nsec >= 1000000000L) {
        hs_deadline.tv_sec += 1;
        hs_deadline.tv_nsec -= 1000000000L;
    }

    // Drive the handshake step by step. Each SSL_do_handshake runs under the
    // SHARED lifetime lock (so ssl_destroy cannot free the SSL mid-step) and the
    // OpenSSL provider lock (the handshake parses the server certificate through
    // the global ASN.1/decoder registries). Both are released before the poll()
    // below, so the network wait never blocks the data path.
    int max_attempts = 1000;  // Safety net; the wall-clock deadline is the real bound
    int attempt = 0;
    int result = -1;
    int handshake_timed_out = 0;

    while (attempt < max_attempts) {
        // The TLS handshake parses the server certificate / public key through
        // OpenSSL's ASN.1 decoder + provider/namemap machinery (OSSL_DECODER,
        // DER2KEY, ERR_pop_to_mark). These mutate GLOBAL OpenSSL provider and
        // decoder registries shared by every thread, so the step runs under
        // g_openssl_lock to make it mutually exclusive with the data path's
        // digest/RAND/SHA calls and with other concurrent handshakes. The
        // lifetime lock is taken SHARED so ssl_destroy cannot free this SSL while
        // the step runs. Both are released before the poll() below — the actual
        // network wait must never hold them, or a slow handshake would freeze
        // every send on the primary connection.
        pthread_rwlock_rdlock(&g_tls_use_lock);
        pthread_mutex_lock(&g_openssl_lock);
        result = SSL_do_handshake(ctx->ssl);
        // SSL_get_error inspects the SSL state set by the step above, so read it
        // while the SSL object is still pinned by the lifetime lock.
        int ssl_error = (result == 1) ? 0 : SSL_get_error(ctx->ssl, result);
        pthread_mutex_unlock(&g_openssl_lock);
        pthread_rwlock_unlock(&g_tls_use_lock);

        if (result == 1) {
            // Handshake successful
            break;
        }

        if (ssl_error == SSL_ERROR_WANT_READ || ssl_error == SSL_ERROR_WANT_WRITE) {
            attempt++;
            struct timespec now_ts;
            clock_gettime(CLOCK_MONOTONIC, &now_ts);
            long remaining_ms =
                (long)(hs_deadline.tv_sec - now_ts.tv_sec) * 1000L +
                (long)(hs_deadline.tv_nsec - now_ts.tv_nsec) / 1000000L;
            if (remaining_ms <= 0) {
                handshake_timed_out = 1;
                break;
            }
            // Wait for the socket WITHOUT holding any lock: sends on other links
            // (and on this link once it is up) are never blocked here.
            struct pollfd pfd;
            pfd.fd = socket_fd;
            pfd.events = (ssl_error == SSL_ERROR_WANT_READ) ? POLLIN : POLLOUT;
            pfd.revents = 0;
            poll(&pfd, 1, (int)remaining_ms);
            continue;
        }
        
        // Other error - handshake failed
        unsigned long err_detail = ERR_get_error();
        long verify_result = SSL_get_verify_result(ctx->ssl);
        if (ctx->verify_peer && verify_result != X509_V_OK) {
            g_tls_last_verify_code = (int)verify_result;
        }
        if (ssl_error == SSL_ERROR_SYSCALL) {
            // errno==0 means unexpected EOF (server closed connection)
            LOGE("SSL handshake failed: error=%d SSL_ERROR_SYSCALL errno=%d (%s) detail=%lu (%s)",
                 ssl_error, errno, strerror(errno), err_detail,
                 err_detail ? ERR_error_string(err_detail, NULL) : "EOF/no-detail");
            ssl_set_last_error("syscall errno=%d %s (openssl=%s)", errno, strerror(errno),
                 err_detail ? ERR_error_string(err_detail, NULL) : "eof");
        } else {
            const char* verify_str =
                (verify_result != X509_V_OK) ? X509_verify_cert_error_string(verify_result) : NULL;
            LOGE("SSL handshake failed: error=%d detail=%lu (%s) verify=%s", ssl_error, err_detail,
                 err_detail ? ERR_error_string(err_detail, NULL) : "none",
                 verify_str ? verify_str : "ok");
            ssl_set_last_error("err=%d openssl=%s verify=%s", ssl_error,
                 err_detail ? ERR_error_string(err_detail, NULL) : "none",
                 verify_str ? verify_str : "ok");
        }
        if (orig_flags >= 0) fcntl(socket_fd, F_SETFL, orig_flags);
        pthread_mutex_lock(&g_openssl_lock);
        SSL_free(ctx->ssl);
        pthread_mutex_unlock(&g_openssl_lock);
        ctx->ssl = NULL;
        return g_tls_last_verify_code != 0 ? -2 : -1;
    }

    // Restore the caller's socket mode before returning in every case.
    if (orig_flags >= 0) {
        fcntl(socket_fd, F_SETFL, orig_flags);
    }

    if (result != 1) {
        if (handshake_timed_out) {
            LOGE("SSL handshake timed out after %d ms (%d attempts)",
                 HANDSHAKE_DEADLINE_MS, attempt);
            ssl_set_last_error("timeout %dms (%d attempts)", HANDSHAKE_DEADLINE_MS, attempt);
        } else {
            LOGE("SSL handshake did not complete after %d attempts", max_attempts);
            ssl_set_last_error("incomplete after %d attempts", max_attempts);
        }
        pthread_mutex_lock(&g_openssl_lock);
        SSL_free(ctx->ssl);
        pthread_mutex_unlock(&g_openssl_lock);
        ctx->ssl = NULL;
        return -1;
    }
    
    // Hostname/IP verification without chain verification: SSL_VERIFY_NONE
    // skips the verify callback, so check the peer certificate explicitly.
    if (verify_hostname && !ctx->verify_peer) {
        X509* peer = SSL_get1_peer_certificate(ctx->ssl);
        int has_peer = (peer != NULL);
        int match = 0;
        int is_ip = 0;
        struct in_addr ipv4;
        struct in6_addr ipv6;
        if (peer != NULL) {
            is_ip = (inet_pton(AF_INET, hostname, &ipv4) == 1 ||
                     inet_pton(AF_INET6, hostname, &ipv6) == 1);
            if (is_ip) {
                match = X509_check_ip_asc(peer, hostname, 0) == 1;
            } else {
                match = X509_check_host(peer, hostname, 0, 0, NULL) == 1;
            }
            X509_free(peer);
        }
        if (!match) {
            g_tls_last_verify_code = has_peer
                ? (is_ip ? X509_V_ERR_IP_ADDRESS_MISMATCH : X509_V_ERR_HOSTNAME_MISMATCH)
                : X509_V_ERR_APPLICATION_VERIFICATION;
            const char* reason = X509_verify_cert_error_string(g_tls_last_verify_code);
            LOGE("SSL hostname verification failed for %s: %s", hostname, reason);
            ssl_set_last_error("verify=%s (%s)", reason ? reason : "hostname mismatch", hostname);
            if (orig_flags >= 0) fcntl(socket_fd, F_SETFL, orig_flags);
            pthread_mutex_lock(&g_openssl_lock);
            SSL_free(ctx->ssl);
            pthread_mutex_unlock(&g_openssl_lock);
            ctx->ssl = NULL;
            return -2;
        }
    }

    ctx->connected = 1;
    // Log negotiated TLS version and cipher
    int tls_ver = SSL_version(ctx->ssl);
    const char* ver_str = SSL_get_version(ctx->ssl);
    const char* cipher = SSL_get_cipher(ctx->ssl);
    LOGD("SSL handshake successful after %d attempts (version: %s / 0x%04X, cipher: %s)", 
         attempt + 1, ver_str ? ver_str : "unknown", tls_ver,
         cipher ? cipher : "unknown");
    
    // Set SSL modes matching reference SoftEther implementation
    SSL_set_mode(ctx->ssl, SSL_MODE_AUTO_RETRY);
    SSL_set_mode(ctx->ssl, SSL_MODE_ACCEPT_MOVING_WRITE_BUFFER);

    return 0;
}

int ssl_read(ssl_context_t* ctx, uint8_t* buffer, size_t len) {
    if (ctx == NULL || ctx->ssl == NULL || !ctx->connected) {
        return -1;
    }

    // Lifetime lock only (shared): keeps the SSL object alive against a
    // concurrent ssl_destroy without serializing I/O across links. I/O on this
    // same SSL object is already exclusive via the caller's per-link io_mutex.
    pthread_rwlock_rdlock(&g_tls_use_lock);

    int result;
    for (;;) {
        if (!ctx->connected) {
            LOGE("SSL read: connection lost");
            pthread_rwlock_unlock(&g_tls_use_lock);
            return -1;
        }
        // NOTE: deliberately NOT under g_openssl_lock. A process-global lock
        // held across this blocking SSL_read (up to SO_RCVTIMEO) stalled reads
        // and writes on every other link — see the g_tls_use_lock comment above.
        result = SSL_read(ctx->ssl, buffer, (int)len);
        if (result > 0) {
            break;
        }
        int ssl_error = SSL_get_error(ctx->ssl, result);
        if (ssl_error == SSL_ERROR_WANT_READ || ssl_error == SSL_ERROR_WANT_WRITE) {
            // Nothing available to read right now: report "no data".
            pthread_rwlock_unlock(&g_tls_use_lock);
            return SE_SSL_READ_TIMEOUT;
        }
        if (ssl_error == SSL_ERROR_SYSCALL && errno == EINTR) {
            continue;
        }
        if (ssl_error == SSL_ERROR_SYSCALL && (errno == EAGAIN || errno == EWOULDBLOCK)) {
            // SO_RCVTIMEO expired: the peer sent nothing for the whole socket
            // timeout. This is "no data yet" — the receive loop keeps the link
            // alive instead of reconnecting. Mirrors the reference client, where
            // a socket timeout surfaces as SOCK_LATER and the loop polls again.
            LOGW("SSL read timed out (errno=%d)", errno);
            pthread_rwlock_unlock(&g_tls_use_lock);
            return SE_SSL_READ_TIMEOUT;
        }
        unsigned long err_detail = ERR_get_error();
        LOGE("SSL read error: %d, detail: %lu (%s)", ssl_error, err_detail,
             err_detail ? ERR_error_string(err_detail, NULL) : "none");
        break;
    }

    if (result == 0) {
        int ssl_error = SSL_get_error(ctx->ssl, result);
        unsigned long err_detail = ERR_get_error();
        if (ssl_error == SSL_ERROR_ZERO_RETURN) {
            LOGD("SSL connection closed by peer (clean shutdown)");
        } else if (ssl_error == SSL_ERROR_SYSCALL) {
            LOGE("SSL read syscall error: errno=%d", errno);
        } else {
            LOGE("SSL read returned 0, ssl_error=%d, detail=%lu (%s)", ssl_error,
                 err_detail, err_detail ? ERR_error_string(err_detail, NULL) : "none");
        }
    }
    pthread_rwlock_unlock(&g_tls_use_lock);
    return result;
}

int ssl_write(ssl_context_t* ctx, const uint8_t* data, size_t len) {
    if (ctx == NULL || ctx->ssl == NULL || !ctx->connected) {
        return -1;
    }

    // Lifetime lock only (shared) — see ssl_read. Writers must NOT take a
    // process-global lock: an SSL_write that blocks on a full send buffer
    // (SO_SNDTIMEO) would otherwise stall reads and writes on every other link.
    // Exclusion on this same SSL object comes from the caller's per-link io_mutex.
    pthread_rwlock_rdlock(&g_tls_use_lock);
    int result = SSL_write(ctx->ssl, data, (int)len);
    int ssl_error = 0;
    if (result < 0) {
        ssl_error = SSL_get_error(ctx->ssl, result);
    }
    pthread_rwlock_unlock(&g_tls_use_lock);
    if (result < 0 && ssl_error != SSL_ERROR_WANT_READ && ssl_error != SSL_ERROR_WANT_WRITE) {
        LOGE("SSL write error: %d", ssl_error);
    }
    return result;
}

void ssl_shutdown(ssl_context_t* ctx) {
    if (ctx == NULL || ctx->ssl == NULL) {
        return;
    }

    // Lifetime lock only (shared): SSL_shutdown must not take the global lock,
    // or a slow close_notify write would stall I/O on every other link. It runs
    // under the caller's per-link io_mutex, which keeps this SSL object exclusive.
    pthread_rwlock_rdlock(&g_tls_use_lock);
    SSL_shutdown(ctx->ssl);
    ctx->connected = 0;
    pthread_rwlock_unlock(&g_tls_use_lock);
}

int ssl_has_pending(ssl_context_t* ctx) {
    if (ctx == NULL) return 0;
    pthread_rwlock_rdlock(&g_tls_use_lock);
    SSL* s = ctx->ssl;  // read ctx->ssl under the lock, not before it
    int pending = (s != NULL && SSL_pending(s) > 0) ? 1 : 0;
    pthread_rwlock_unlock(&g_tls_use_lock);
    return pending;
}

// MD5 hashing
void md5_hash(const uint8_t* data, size_t data_len, uint8_t* hash) {
    if (data == NULL || hash == NULL) {
        LOGE("md5_hash: Invalid parameters");
        return;
    }
    ssl_init_library();

    pthread_mutex_lock(&g_openssl_lock);

    unsigned int hash_len = 0;
    unsigned char md_buf[EVP_MAX_MD_SIZE];
    EVP_MD_CTX* mdctx = EVP_MD_CTX_new();
    
    if (mdctx == NULL) {
        LOGE("md5_hash: Failed to create EVP_MD_CTX");
        pthread_mutex_unlock(&g_openssl_lock);
        return;
    }
    
    if (!EVP_DigestInit_ex(mdctx, EVP_md5(), NULL)) {
        LOGE("md5_hash: EVP_DigestInit_ex failed");
        EVP_MD_CTX_free(mdctx);
        pthread_mutex_unlock(&g_openssl_lock);
        return;
    }
    
    if (!EVP_DigestUpdate(mdctx, data, data_len)) {
        LOGE("md5_hash: EVP_DigestUpdate failed");
        EVP_MD_CTX_free(mdctx);
        pthread_mutex_unlock(&g_openssl_lock);
        return;
    }
    
    if (!EVP_DigestFinal_ex(mdctx, md_buf, &hash_len)) {
        LOGE("md5_hash: EVP_DigestFinal_ex failed");
        EVP_MD_CTX_free(mdctx);
        pthread_mutex_unlock(&g_openssl_lock);
        return;
    }
    
    EVP_MD_CTX_free(mdctx);
    pthread_mutex_unlock(&g_openssl_lock);
    
    if (hash_len != MD5_HASH_SIZE) {
        LOGE("md5_hash: Unexpected hash length %u (expected %d)", hash_len, MD5_HASH_SIZE);
        return;
    }
    
    memcpy(hash, md_buf, MD5_HASH_SIZE);
    LOGD("md5_hash: Successfully hashed %zu bytes", data_len);
}

// SHA1 hashing
void sha1_hash(const uint8_t* data, size_t data_len, uint8_t* hash) {
    if (data == NULL || hash == NULL) {
        LOGE("sha1_hash: Invalid parameters");
        return;
    }
    ssl_init_library();

    pthread_mutex_lock(&g_openssl_lock);

    unsigned int hash_len = 0;
    unsigned char md_buf[EVP_MAX_MD_SIZE];
    EVP_MD_CTX* mdctx = EVP_MD_CTX_new();
    
    if (mdctx == NULL) {
        LOGE("sha1_hash: Failed to create EVP_MD_CTX");
        pthread_mutex_unlock(&g_openssl_lock);
        return;
    }
    
    if (!EVP_DigestInit_ex(mdctx, EVP_sha1(), NULL)) {
        LOGE("sha1_hash: EVP_DigestInit_ex failed");
        EVP_MD_CTX_free(mdctx);
        pthread_mutex_unlock(&g_openssl_lock);
        return;
    }
    
    if (!EVP_DigestUpdate(mdctx, data, data_len)) {
        LOGE("sha1_hash: EVP_DigestUpdate failed");
        EVP_MD_CTX_free(mdctx);
        pthread_mutex_unlock(&g_openssl_lock);
        return;
    }
    
    if (!EVP_DigestFinal_ex(mdctx, md_buf, &hash_len)) {
        LOGE("sha1_hash: EVP_DigestFinal_ex failed");
        EVP_MD_CTX_free(mdctx);
        pthread_mutex_unlock(&g_openssl_lock);
        return;
    }
    
    EVP_MD_CTX_free(mdctx);
    pthread_mutex_unlock(&g_openssl_lock);
    
    if (hash_len != SHA1_HASH_SIZE) {
        LOGE("sha1_hash: Unexpected hash length %u (expected %d)", hash_len, SHA1_HASH_SIZE);
        return;
    }
    
    memcpy(hash, md_buf, SHA1_HASH_SIZE);
}

// SHA-0 (the original SHA-1 with no message-schedule rotation). SoftEther's
// Hash() maps sha=true to Internal_SHA0, so the password authentication chain
// (HashPassword / SecurePassword) MUST use SHA-0, not SHA-1.
void sha0_hash(const uint8_t* data, size_t data_len, uint8_t* hash) {
    if (data == NULL || hash == NULL) {
        LOGE("sha0_hash: Invalid parameters");
        return;
    }

    static const uint32_t k0 = 0x5A827999, k1 = 0x6ED9EBA1;
    static const uint32_t k2 = 0x8F1BBCDC, k3 = 0xCA62C1D6;
    uint32_t h[5] = {0x67452301, 0xEFCDAB89, 0x98BADCFE, 0x10325476, 0xC3D2E1F0};

    size_t mlen = data_len;
    size_t padded = ((mlen + 8) / 64 + 1) * 64;
    uint8_t* buf = (uint8_t*)calloc(1, padded);
    if (buf == NULL) {
        LOGE("sha0_hash: calloc failed");
        return;
    }
    memcpy(buf, data, mlen);
    buf[mlen] = 0x80;
    uint64_t bits = (uint64_t)mlen * 8;
    for (int i = 0; i < 8; i++) {
        buf[padded - 1 - i] = (uint8_t)(bits >> (8 * i));
    }

    uint32_t w[80];
    for (size_t off = 0; off < padded; off += 64) {
        for (int i = 0; i < 16; i++) {
            w[i] = ((uint32_t)buf[off + i * 4] << 24) |
                   ((uint32_t)buf[off + i * 4 + 1] << 16) |
                   ((uint32_t)buf[off + i * 4 + 2] << 8) |
                   ((uint32_t)buf[off + i * 4 + 3]);
        }
        for (int i = 16; i < 80; i++) {
            w[i] = w[i - 3] ^ w[i - 8] ^ w[i - 14] ^ w[i - 16];
        }

        uint32_t a = h[0], b = h[1], c = h[2], d = h[3], e = h[4];
        for (int i = 0; i < 80; i++) {
            uint32_t f, k;
            if (i < 20) {
                f = (b & c) | ((~b) & d);
                k = k0;
            } else if (i < 40) {
                f = b ^ c ^ d;
                k = k1;
            } else if (i < 60) {
                f = (b & c) | (b & d) | (c & d);
                k = k2;
            } else {
                f = b ^ c ^ d;
                k = k3;
            }
            uint32_t t = ((a << 5) | (a >> 27)) + f + e + k + w[i];
            e = d;
            d = c;
            c = (b << 30) | (b >> 2);
            b = a;
            a = t;
        }
        h[0] += a; h[1] += b; h[2] += c; h[3] += d; h[4] += e;
    }

    for (int i = 0; i < 5; i++) {
        hash[i * 4] = (uint8_t)(h[i] >> 24);
        hash[i * 4 + 1] = (uint8_t)(h[i] >> 16);
        hash[i * 4 + 2] = (uint8_t)(h[i] >> 8);
        hash[i * 4 + 3] = (uint8_t)(h[i]);
    }
    free(buf);
}
