// Only PluginRuntimeService's isolated UID loads this library. A service owns one interpreter.
#define PY_SSIZE_T_CLEAN
#include <Python.h>
#include <dlfcn.h>
#include <jni.h>
#include <stdint.h>

// This single worker thread retains the GIL across JNI calls. Android tears down the process on unbind.
static PyObject *dispatch;
static int started;

static int extension(const char *name, const char *library, const char *symbol) {
    // Only packaged, hash-pinned targets are registered. No paths come from plugins or their metadata.
    void *handle = dlopen(library, RTLD_NOW | RTLD_LOCAL);
    if (!handle) return 0;
    PyObject *(*init)(void) = (PyObject *(*)(void)) dlsym(handle, symbol);
    return init && PyImport_AppendInittab(name, init) == 0;
}

// Only fixed stage numbers cross Binder on failure. Never expose paths, source, or exception text.
JNIEXPORT jint JNICALL
Java_me_s0nd3r_rustgram_plugins_PluginRuntimeService_initialize(JNIEnv *env, jclass cls, jstring root) {
    (void)cls;
    if (started || !root) return 1;
    started = 1;
    int stage = 32;
#define EXTENSION(mod) if (!extension(#mod, "librgp_" #mod ".so", "PyInit_" #mod)) return stage; stage++;
#include "extensions.inc"
#undef EXTENSION
    const char *apk = (*env)->GetStringUTFChars(env, root, NULL);
    if (!apk) return 2;
    wchar_t *path = Py_DecodeLocale(apk, NULL);
    (*env)->ReleaseStringUTFChars(env, root, apk);
    if (!path) return 3;
    PyConfig config;
    PyConfig_InitIsolatedConfig(&config);
    config.site_import = 0;
    config.write_bytecode = 0;
    config.install_signal_handlers = 0;
    config.use_frozen_modules = 1;
    config.module_search_paths_set = 1;
    PyStatus status = PyWideStringList_Append(&config.module_search_paths, path);
    PyMem_RawFree(path);
    if (!PyStatus_Exception(status)) status = PyConfig_SetString(&config, &config.home, L"/");
    if (!PyStatus_Exception(status)) status = PyConfig_SetString(&config, &config.program_name, L"rustgram");
    if (!PyStatus_Exception(status)) status = Py_InitializeFromConfig(&config);
    PyConfig_Clear(&config);
    if (PyStatus_Exception(status)) return 4;
    PyObject *module = PyImport_ImportModule("rustgram_dispatch");
    if (module) {
        dispatch = PyObject_GetAttrString(module, "dispatch");
        Py_DECREF(module);
    }
    if (!dispatch || !PyCallable_Check(dispatch)) {
        int error = PyErr_ExceptionMatches(PyExc_ModuleNotFoundError) ? 5 :
                    PyErr_ExceptionMatches(PyExc_ImportError) ? 6 :
                    PyErr_ExceptionMatches(PyExc_OSError) ? 7 : 8;
        PyErr_Clear();
        return error;
    }
    return 0;
}

static PyObject *copy_bytes(JNIEnv *env, jbyteArray array) {
    if (!array) return Py_NewRef(Py_None);
    jsize len = (*env)->GetArrayLength(env, array);
    PyObject *data = PyBytes_FromStringAndSize(NULL, len);
    if (!data) return NULL;
    if (len) (*env)->GetByteArrayRegion(env, array, 0, len, (jbyte *)PyBytes_AS_STRING(data));
    if ((*env)->ExceptionCheck(env)) {
        Py_DECREF(data);
        return NULL;
    }
    return data;
}

JNIEXPORT jbyteArray JNICALL
Java_me_s0nd3r_rustgram_plugins_PluginRuntimeService_execute(JNIEnv *env, jclass cls,
                                                              jbyteArray request, jbyteArray source) {
    (void)cls;
    if (!dispatch || !request) return NULL;
    jbyteArray result = NULL;
    PyObject *body = copy_bytes(env, request);
    PyObject *code = body ? copy_bytes(env, source) : NULL;
    PyObject *response = code ? PyObject_CallFunctionObjArgs(dispatch, body, code, NULL) : NULL;
    if (response && PyBytes_Check(response)) {
        Py_ssize_t n = PyBytes_GET_SIZE(response);
        if (n > 0 && n <= 128 * 1024) {
            result = (*env)->NewByteArray(env, (jsize)n);
            if (result) (*env)->SetByteArrayRegion(env, result, 0, (jsize)n, (jbyte *)PyBytes_AS_STRING(response));
        }
    }
    Py_XDECREF(response);
    Py_XDECREF(code);
    Py_XDECREF(body);
    // Never log a traceback containing plugin source, settings or chat text.
    PyErr_Clear();
    return result;
}
