package main

import (
	"fmt"
	"os"
	"os/exec"
	"syscall"
	"time"
)

func main() {
	syscall.Mount("proc", "/proc", "proc", 0, "")
	syscall.Mount("tmpfs", "/tmp", "tmpfs", 0, "mode=1777")
	cmd := exec.Command("/jre/bin/java", "-Xmx512m", "-XX:ActiveProcessorCount=2", "-Djava.io.tmpdir=/tmp", "-cp", "/cp/*:/cp", "Retry")
	cmd.Stdout, cmd.Stderr = os.Stdout, os.Stderr
	cmd.Dir = "/tmp"
	cmd.Env = []string{"TMPDIR=/tmp", "HOME=/tmp", "LANG=C.UTF-8", "LD_LIBRARY_PATH=/jre/lib:/jre/lib/server:/usr/lib:/lib"}
	cmd.SysProcAttr = &syscall.SysProcAttr{Credential: &syscall.Credential{Uid: 65534, Gid: 65534}}
	start := time.Now()
	err := cmd.Run()
	fmt.Printf("HD4_JUNIT elapsed=%v result=%v\n", time.Since(start), err)
	time.Sleep(time.Second)
	syscall.Reboot(syscall.LINUX_REBOOT_CMD_POWER_OFF)
	select {}
}
