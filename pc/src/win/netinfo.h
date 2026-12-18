/* Geck Remote - local IPv4 adapter enumeration and ranking. */
#ifndef GECK_NETINFO_H
#define GECK_NETINFO_H

#include <winsock2.h>
#include <windows.h>

#ifdef __cplusplus
extern "C" {
#endif

typedef struct {
    char name[128];        /* friendly name: "Беспроводная сеть", "Ethernet" */
    char desc[160];        /* adapter description */
    char ip[32];           /* IPv4 dotted */
    char gateway[32];      /* empty if none */
    int is_up;
    int has_gateway;
    int is_virtual;        /* loopback / VPN / virtual heuristic */
    int score;             /* higher = better default choice */
} geck_adapter;

/* Fill out up to max entries; returns count. */
int geck_list_adapters(geck_adapter *out, int max);

#ifdef __cplusplus
}
#endif

#endif
