/*
 * This is the source code of tgnet library v. 1.1
 * It is licensed under GNU GPL v. 2 or later.
 * You should have received a copy of the license in this archive (see LICENSE).
 *
 * Copyright Nikolai Kudashov, 2015-2018.
 */

#ifndef FILELOG_H
#define FILELOG_H

#include <android/log.h>
#include <cstdarg>
#include <string>

class FileLog {
public:
    FileLog() = default;
    void init(std::string) {}
    static void fatal(const char *message, ...) __attribute__((format (printf, 1, 2))) {
#ifdef DEBUG_VERSION
        va_list argptr;
        va_start(argptr, message);
        __android_log_vprint(ANDROID_LOG_ERROR, "tgnet", message, argptr);
        va_end(argptr);
#else
        (void) message;
#endif
    }
    static void e(const char *message, ...) __attribute__((format (printf, 1, 2))) {
#ifdef DEBUG_VERSION
        va_list argptr;
        va_start(argptr, message);
        __android_log_vprint(ANDROID_LOG_ERROR, "tgnet", message, argptr);
        va_end(argptr);
#else
        (void) message;
#endif
    }
    static void w(const char *message, ...) __attribute__((format (printf, 1, 2))) {
#ifdef DEBUG_VERSION
        va_list argptr;
        va_start(argptr, message);
        __android_log_vprint(ANDROID_LOG_WARN, "tgnet", message, argptr);
        va_end(argptr);
#else
        (void) message;
#endif
    }
    static void d(const char *message, ...) __attribute__((format (printf, 1, 2))) {
#ifdef DEBUG_VERSION
        va_list argptr;
        va_start(argptr, message);
        __android_log_vprint(ANDROID_LOG_DEBUG, "tgnet", message, argptr);
        va_end(argptr);
#else
        (void) message;
#endif
    }
    static void ref(const char *) {}
    static void delref(const char *) {}

    static FileLog &getInstance() {
        static FileLog instance;
        return instance;
    }
};

inline bool LOGS_ENABLED = false;

#define DEBUG_FATAL FileLog::getInstance().fatal
#define DEBUG_E FileLog::getInstance().e
#define DEBUG_W FileLog::getInstance().w
#define DEBUG_D FileLog::getInstance().d

#define DEBUG_REF FileLog::getInstance().ref
#define DEBUG_DELREF FileLog::getInstance().delref

#endif
