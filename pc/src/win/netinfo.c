/* Geck Remote - local IPv4 adapter enumeration and ranking. */
#include "netinfo.h"
#include <ws2tcpip.h>
#include <iphlpapi.h>
#include <stdio.h>
#include <string.h>

static void wide_to_utf8(const wchar_t *w, char *out, int cap) {
    if (!w) { out[0] = 0; return; }
    WideCharToMultiByte(CP_UTF8, 0, w, -1, out, cap, NULL, NULL);
}

static int looks_virtual(const char *name, const char *desc) {
    static const char *kw[] = {
        "virtual", "vmware", "virtualbox", "hyper-v", "vethernet", "loopback", "tap-", "tun",
        "wintun", "wireguard", "openvpn", "zerotier", "tailscale", "npcap", "bluetooth", "radmin",
        "hamachi", "docker", "wsl", "npcap", "pseudo", "isatap", "teredo",
        "виртуальный", "виртуал", "loopback", NULL
    };
    char low[400];
    size_t i = 0;
    for (const char *s = name; *s && i + 1 < sizeof(low); s++) low[i++] = (char)((*s >= 'A' && *s <= 'Z') ? *s + 32 : *s);
    for (const char *s = desc; *s && i + 1 < sizeof(low); s++) low[i++] = (char)((*s >= 'A' && *s <= 'Z') ? *s + 32 : *s);
    low[i] = 0;
    for (int k = 0; kw[k]; k++) if (strstr(low, kw[k])) return 1;
    return 0;
}

/* avoid dragging in CRT locale transform: ASCII lowercase only for latin names */
int geck_list_adapters(geck_adapter *out, int max) {
    ULONG size = 16384;
    PIP_ADAPTER_ADDRESSES addrs = NULL;
    for (int attempt = 0; attempt < 3; attempt++) {
        addrs = (PIP_ADAPTER_ADDRESSES)malloc(size);
        if (!addrs) return 0;
        ULONG rc = GetAdaptersAddresses(AF_INET, GAA_FLAG_INCLUDE_GATEWAYS | GAA_FLAG_SKIP_ANYCAST | GAA_FLAG_SKIP_MULTICAST, NULL, addrs, &size);
        if (rc == NO_ERROR) break;
        free(addrs);
        addrs = NULL;
        if (rc != ERROR_BUFFER_OVERFLOW) return 0;
    }
    if (!addrs) return 0;

    int count = 0;
    for (PIP_ADAPTER_ADDRESSES a = addrs; a && count < max; a = a->Next) {
        if (a->OperStatus != IfOperStatusUp && a->IfType != IF_TYPE_IEEE80211 && a->IfType != IF_TYPE_ETHERNET_CSMACD) {
            /* keep only up adapters */
        }
        if (a->OperStatus != IfOperStatusUp) continue;
        if (a->IfType == IF_TYPE_SOFTWARE_LOOPBACK) continue;

        /* find IPv4 unicast, skip APIPA 169.254.* */
        char ip[32] = "";
        for (PIP_ADAPTER_UNICAST_ADDRESS u = a->FirstUnicastAddress; u; u = u->Next) {
            if (!u->Address.lpSockaddr || u->Address.lpSockaddr->sa_family != AF_INET) continue;
            struct sockaddr_in *sin = (struct sockaddr_in *)u->Address.lpSockaddr;
            inet_ntop(AF_INET, &sin->sin_addr, ip, sizeof(ip));
            if (sin->sin_addr.s_addr == 0) continue;
            if ((ntohl(sin->sin_addr.s_addr) >> 16) == 0xA9FE) continue; /* 169.254.x.x */
            break;
        }
        if (!ip[0]) continue;

        geck_adapter ad;
        memset(&ad, 0, sizeof(ad));
        wide_to_utf8(a->FriendlyName, ad.name, sizeof(ad.name));
        wide_to_utf8(a->Description, ad.desc, sizeof(ad.desc));
        strncpy(ad.ip, ip, sizeof(ad.ip) - 1);
        ad.is_up = 1;

        char gw[32] = "";
        for (PIP_ADAPTER_GATEWAY_ADDRESS g = a->FirstGatewayAddress; g; g = g->Next) {
            if (!g->Address.lpSockaddr || g->Address.lpSockaddr->sa_family != AF_INET) continue;
            struct sockaddr_in *sin = (struct sockaddr_in *)g->Address.lpSockaddr;
            inet_ntop(AF_INET, &sin->sin_addr, gw, sizeof(gw));
            if (gw[0]) break;
        }
        strncpy(ad.gateway, gw, sizeof(ad.gateway) - 1);
        ad.has_gateway = gw[0] != 0;
        ad.is_virtual = looks_virtual(ad.name, ad.desc);

        int score = 0;
        if (ad.has_gateway) score += 100;
        if (a->IfType == IF_TYPE_IEEE80211) score += 50;
        else if (a->IfType == IF_TYPE_ETHERNET_CSMACD) score += 40;
        if (!ad.is_virtual) score += 30;
        else score -= 50;
        ad.score = score;
        out[count++] = ad;
    }
    free(addrs);

    /* sort by score desc (insertion sort) */
    for (int i = 1; i < count; i++) {
        geck_adapter key = out[i];
        int j = i - 1;
        while (j >= 0 && out[j].score < key.score) { out[j + 1] = out[j]; j--; }
        out[j + 1] = key;
    }
    return count;
}
