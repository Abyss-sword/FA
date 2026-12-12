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

/* Creates the AppContainer profile used by fa-pi-supervisor.exe --appcontainer.
 * Must run elevated once per machine; prints the SID for ACL setup. */
int wmain(int argc, wchar_t **argv) {
    const wchar_t *name = argc > 1 ? argv[1] : L"FitnessAnalyzer.PiAgent";
    PSID sid = NULL;
    HRESULT hr = CreateAppContainerProfile(name, L"FitnessAnalyzer Pi Agent",
            L"Isolated Pi sidecar runtime", NULL, 0, &sid);
    if (hr == HRESULT_FROM_WIN32(ERROR_ALREADY_EXISTS)) {
        hr = DeriveAppContainerSidFromAppContainerName(name, &sid);
    }
    if (FAILED(hr)) {
        fwprintf(stderr, L"SETUP_FAIL hr=0x%08lx err=%lu\n", (unsigned long)hr, GetLastError());
        return 2;
    }
    LPWSTR text = NULL;
    if (!ConvertSidToStringSidW(sid, &text)) {
        fwprintf(stderr, L"SETUP_SID_FAIL=%lu\n", GetLastError());
        return 3;
    }
    wprintf(L"APPCONTAINER_PROFILE=%ls\nAPPCONTAINER_SID=%ls\n", name, text);
    LocalFree(text);
    return 0;
}
