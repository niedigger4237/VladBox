/* SPDX-License-Identifier: GPL-3.0 */
#define _GNU_SOURCE
#include "nf_sysctl_wal.h"
#include <assert.h>
#include <fcntl.h>
#include <inttypes.h>
#include <stdio.h>
#include <stdlib.h>
#include <string.h>
#include <unistd.h>
#include <sys/stat.h>
int main(void) {
    char path[]="/tmp/nf-wal-XXXXXX";
    assert(mkdtemp(path));
    int fd=open(path,O_RDONLY|O_DIRECTORY|O_CLOEXEC);
    assert(fd>=0);
    struct nf_wal w={0},r={0};
    assert(nf_wal_current_scope(&w.scope)==0);
    w.pidns_dev=1;w.pidns_ino=2;w.child_count=1;
    w.children[0]=(struct nf_child_identity){.pid=123,.start_ticks=456,.exe_dev=7,.exe_ino=8};
    assert(nf_wal_load(fd,&w.scope,&r)==NF_WAL_ABSENT);
    w.count=1;w.records[0]=(struct nf_wal_record){.ifindex=42,.kind=NF_ROUTE_LOCALNET,.desired=1,.name="ap0"};
    assert(nf_wal_save(fd,&w)==0);
    assert(nf_wal_load(fd,&w.scope,&r)==NF_WAL_OK&&r.count==1&&r.records[0].ifindex==42&&!strcmp(r.records[0].name,"ap0")&&r.records[0].desired==1);
    assert(r.pidns_ino==2&&r.child_count==1&&r.children[0].start_ticks==456);
    /* Exact line delimiters and overflow must be rejected for both header
       and child final fields, without modifying the input buffer. */
    const char *bad_fields[]={"1 ","1 extra","18446744073709551616","-1",""};
    for(size_t i=0;i<sizeof(bad_fields)/sizeof(bad_fields[0]);i++) {
        for(int child=0;child<2;child++) {
            char raw[1024];
            int n=snprintf(raw,sizeof(raw),
                "NF_SYSCTL_V2 %s %" PRIu64 " %" PRIu64 " 1 2 %s\n123 456 7 %s\n42 %u 0 1 ap0\n",
                w.scope.boot_id,w.scope.netns_dev,w.scope.netns_ino,
                child?"1":bad_fields[i],child?bad_fields[i]:"8",(unsigned)NF_ROUTE_LOCALNET);
            assert(n>0&&(size_t)n<sizeof(raw));
            int malformed=openat(fd,NF_WAL_FILE,O_WRONLY|O_TRUNC|O_NOFOLLOW);
            assert(malformed>=0&&write(malformed,raw,(size_t)n)==n);
            assert(close(malformed)==0);
            assert(nf_wal_load(fd,&w.scope,&r)==NF_WAL_ERROR);
        }
    }
    assert(nf_wal_save(fd,&w)==0);
    w.child_count=0;assert(nf_wal_save(fd,&w)!=0);w.child_count=1;
    struct nf_wal_scope other=w.scope;other.boot_id[0]=other.boot_id[0]=='a'?'b':'a';
    assert(nf_wal_load(fd,&other,&r)==NF_WAL_STALE_BOOT&&r.count==0);
    other=w.scope;other.netns_ino++;
    assert(nf_wal_load(fd,&other,&r)==NF_WAL_ERROR&&r.count==0);
    w.count=2;w.records[1]=w.records[0];
    assert(nf_wal_save(fd,&w)!=0);
    assert(nf_wal_load(fd,&w.scope,&r)==NF_WAL_OK&&r.count==1);
    w.count=1;strcpy(w.records[0].name,"all");
    assert(nf_wal_save(fd,&w)!=0);
    int bad=openat(fd,NF_WAL_FILE,O_WRONLY|O_TRUNC|O_NOFOLLOW);
    assert(bad>=0&&write(bad,"bad",3)==3);close(bad);
    assert(nf_wal_load(fd,&w.scope,&r)==NF_WAL_ERROR);
    assert(unlinkat(fd,NF_WAL_FILE,0)==0);
    assert(symlinkat("/dev/null",fd,NF_WAL_FILE)==0);
    assert(nf_wal_load(fd,&w.scope,&r)==NF_WAL_ERROR);
    w.count=0;assert(nf_wal_save(fd,&w)!=0);
    assert(unlinkat(fd,NF_WAL_FILE,0)==0);
    assert(nf_wal_save(fd,&w)==0&&nf_wal_load(fd,&w.scope,&r)==NF_WAL_OK&&r.count==0);
    assert(fchmod(fd,0777)==0&&nf_wal_load(fd,&w.scope,&r)==NF_WAL_ERROR);
    assert(fchmod(fd,0700)==0);
    assert(unlinkat(fd,NF_WAL_FILE,0)==0);close(fd);assert(rmdir(path)==0);
    return 0;
}
