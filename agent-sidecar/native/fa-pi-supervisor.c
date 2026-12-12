/* FitnessAnalyzer Pi sidecar supervisor (Windows).
 * Job Object containment + optional AppContainer profile.
 * The target is started suspended, assigned to the job, then resumed. The job
 * kills the whole tree when the supervisor/handles close. No cmd.exe is used.
 */
#ifndef _UNICODE
#define _UNICODE
#endif
#ifndef UNICODE
#define UNICODE
#endif
#include <windows.h>
#include <userenv.h>
#include <sddl.h>
#include <stdio.h>
#include <stdlib.h>
#include <wchar.h>

static void append_quoted(wchar_t *out, size_t cap, const wchar_t *arg) {
    size_t len = wcslen(out);
    if (len + 3 >= cap) return;
    out[len++] = L'"';
    for (size_t i = 0; arg[i] != 0 && len + 3 < cap; ++i) {
        if (arg[i] == L'"') out[len++] = L'\\';
        out[len++] = arg[i];
    }
    out[len++] = L'"';
    out[len] = 0;
}

int wmain(int argc, wchar_t **argv) {
    int start = 1;
    const wchar_t *profile = NULL;
    if (argc > 2 && wcscmp(argv[1], L"--appcontainer") == 0) {
        profile = argv[2];
        start = 3;
    }
    if (start < argc && wcscmp(argv[start], L"--") == 0) start++;
    if (start >= argc) {
        fwprintf(stderr, L"usage: fa-pi-supervisor.exe [--appcontainer <profile>] -- <command> [args...]\n");
        return 64;
    }

    HANDLE job = CreateJobObjectW(NULL, NULL);
    if (job == NULL) {
        fwprintf(stderr, L"supervisor: CreateJobObject failed: %lu\n", GetLastError());
        return 70;
    }
    JOBOBJECT_EXTENDED_LIMIT_INFORMATION limits;
    ZeroMemory(&limits, sizeof(limits));
    limits.BasicLimitInformation.LimitFlags =
        JOB_OBJECT_LIMIT_KILL_ON_JOB_CLOSE |
        JOB_OBJECT_LIMIT_DIE_ON_UNHANDLED_EXCEPTION |
        JOB_OBJECT_LIMIT_ACTIVE_PROCESS |
        JOB_OBJECT_LIMIT_PROCESS_MEMORY |
        JOB_OBJECT_LIMIT_JOB_MEMORY;
    limits.BasicLimitInformation.ActiveProcessLimit = 8;
    limits.ProcessMemoryLimit = (SIZE_T)768 * 1024 * 1024;
    limits.JobMemoryLimit = (SIZE_T)1024 * 1024 * 1024;
    if (!SetInformationJobObject(job, JobObjectExtendedLimitInformation, &limits, sizeof(limits))) {
        fwprintf(stderr, L"supervisor: SetInformationJobObject failed: %lu\n", GetLastError());
        CloseHandle(job);
        return 71;
    }
    JOBOBJECT_BASIC_UI_RESTRICTIONS ui;
    ZeroMemory(&ui, sizeof(ui));
    ui.UIRestrictionsClass = JOB_OBJECT_UILIMIT_HANDLES | JOB_OBJECT_UILIMIT_READCLIPBOARD
        | JOB_OBJECT_UILIMIT_WRITECLIPBOARD | JOB_OBJECT_UILIMIT_SYSTEMPARAMETERS
        | JOB_OBJECT_UILIMIT_DISPLAYSETTINGS | JOB_OBJECT_UILIMIT_GLOBALATOMS
        | JOB_OBJECT_UILIMIT_DESKTOP | JOB_OBJECT_UILIMIT_EXITWINDOWS;
    SetInformationJobObject(job, JobObjectBasicUIRestrictions, &ui, sizeof(ui));

    wchar_t command[32768];
    command[0] = 0;
    for (int i = start; i < argc; ++i) {
        if (i > start) wcscat_s(command, 32768, L" ");
        append_quoted(command, 32768, argv[i]);
    }

    HANDLE stdinRead = GetStdHandle(STD_INPUT_HANDLE);
    HANDLE stdoutWrite = GetStdHandle(STD_OUTPUT_HANDLE);
    HANDLE stderrWrite = GetStdHandle(STD_ERROR_HANDLE);
    if (stdinRead == INVALID_HANDLE_VALUE || stdoutWrite == INVALID_HANDLE_VALUE
            || stderrWrite == INVALID_HANDLE_VALUE) {
        fwprintf(stderr, L"supervisor: missing standard handles\n");
        CloseHandle(job);
        return 72;
    }

    PSID appSid = NULL;
    PSID capabilitySid = NULL;
    SID_AND_ATTRIBUTES capabilities[1];
    SECURITY_CAPABILITIES securityCaps;
    LPPROC_THREAD_ATTRIBUTE_LIST attrs = NULL;
    SIZE_T attrsSize = 0;
    if (profile != NULL) {
        HRESULT hr = DeriveAppContainerSidFromAppContainerName(profile, &appSid);
        if (FAILED(hr)) {
            fwprintf(stderr, L"supervisor: AppContainer profile '%ls' unavailable (0x%08lx); run setup-appcontainer.ps1 first\n", profile, (unsigned long)hr);
            CloseHandle(job);
            return 75;
        }
        LPWSTR sidText = NULL;
        ConvertSidToStringSidW(appSid, &sidText);
        PWSTR folder = NULL;
        hr = GetAppContainerFolderPath(sidText, &folder);
        LocalFree(sidText);
        if (folder != NULL) CoTaskMemFree(folder);
        if (FAILED(hr)) {
            fwprintf(stderr, L"supervisor: AppContainer profile '%ls' is not provisioned; run setup-appcontainer.ps1\n", profile);
            CloseHandle(job);
            return 75;
        }
        if (!ConvertStringSidToSidW(L"S-1-15-3-1", &capabilitySid)) {
            fwprintf(stderr, L"supervisor: internetClient capability SID failed: %lu\n", GetLastError());
            CloseHandle(job);
            return 76;
        }
        capabilities[0].Sid = capabilitySid;
        capabilities[0].Attributes = SE_GROUP_ENABLED;
        securityCaps.AppContainerSid = appSid;
        securityCaps.Capabilities = capabilities;
        securityCaps.CapabilityCount = 1;
        securityCaps.Reserved = 0;
        InitializeProcThreadAttributeList(NULL, 1, 0, &attrsSize);
        attrs = (LPPROC_THREAD_ATTRIBUTE_LIST)HeapAlloc(GetProcessHeap(), 0, attrsSize);
        if (attrs == NULL || !InitializeProcThreadAttributeList(attrs, 1, 0, &attrsSize)) {
            fwprintf(stderr, L"supervisor: attribute list init failed: %lu\n", GetLastError());
            CloseHandle(job);
            return 77;
        }
        if (!UpdateProcThreadAttribute(attrs, 0, PROC_THREAD_ATTRIBUTE_SECURITY_CAPABILITIES,
                &securityCaps, sizeof(securityCaps), NULL, NULL)) {
            fwprintf(stderr, L"supervisor: security capabilities attribute failed: %lu\n", GetLastError());
            DeleteProcThreadAttributeList(attrs); HeapFree(GetProcessHeap(), 0, attrs);
            CloseHandle(job);
            return 78;
        }
    }

    STARTUPINFOEXW si;
    ZeroMemory(&si, sizeof(si));
    si.StartupInfo.cb = sizeof(si);
    si.StartupInfo.dwFlags = STARTF_USESTDHANDLES;
    si.StartupInfo.hStdInput = stdinRead;
    si.StartupInfo.hStdOutput = stdoutWrite;
    si.StartupInfo.hStdError = stderrWrite;
    si.lpAttributeList = attrs;
    DWORD flags = CREATE_SUSPENDED | CREATE_NO_WINDOW;
    if (profile != NULL) flags |= EXTENDED_STARTUPINFO_PRESENT;
    PROCESS_INFORMATION process;
    ZeroMemory(&process, sizeof(process));
    if (!CreateProcessW(NULL, command, NULL, NULL, TRUE, flags, NULL, NULL,
            &si.StartupInfo, &process)) {
        fwprintf(stderr, L"supervisor: CreateProcess failed: %lu\n", GetLastError());
        if (attrs != NULL) { DeleteProcThreadAttributeList(attrs); HeapFree(GetProcessHeap(), 0, attrs); }
        CloseHandle(job);
        return 73;
    }
    if (attrs != NULL) { DeleteProcThreadAttributeList(attrs); HeapFree(GetProcessHeap(), 0, attrs); }

    if (!AssignProcessToJobObject(job, process.hProcess)) {
        fwprintf(stderr, L"supervisor: AssignProcessToJobObject failed: %lu\n", GetLastError());
        TerminateProcess(process.hProcess, 74);
        CloseHandle(process.hThread); CloseHandle(process.hProcess); CloseHandle(job);
        return 74;
    }
    ResumeThread(process.hThread);
    CloseHandle(process.hThread);

    WaitForSingleObject(process.hProcess, INFINITE);
    DWORD exitCode = 1;
    GetExitCodeProcess(process.hProcess, &exitCode);
    CloseHandle(process.hProcess);
    CloseHandle(job);
    if (capabilitySid != NULL) LocalFree(capabilitySid);
    if (appSid != NULL) LocalFree(appSid);
    return (int)exitCode;
}
