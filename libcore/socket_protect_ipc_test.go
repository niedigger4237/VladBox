package libcore

import (
	"errors"
	"net"
	"os"
	"path/filepath"
	"sync"
	"syscall"
	"testing"
	"time"
)

func protectTestFile(t *testing.T) *os.File {
	t.Helper()
	f, err := os.CreateTemp(t.TempDir(), "fd")
	if err != nil { t.Fatal(err) }
	t.Cleanup(func(){ _ = f.Close() })
	return f
}

func TestSocketProtectDelayedFD(t *testing.T) {
	path := filepath.Join(t.TempDir(), "protect")
	l, err := startSocketProtectServer(path, func(fd int) error {
		var st syscall.Stat_t
		return syscall.Fstat(fd, &st)
	})
	if err != nil { t.Fatal(err) }
	defer l.Close()
	c, err := net.DialUnix("unix", nil, &net.UnixAddr{Name:path, Net:"unix"})
	if err != nil { t.Fatal(err) }
	defer c.Close()
	_ = c.SetDeadline(time.Now().Add(2*time.Second))
	time.Sleep(50*time.Millisecond)
	f := protectTestFile(t)
	if _, _, err := c.WriteMsgUnix([]byte{1}, syscall.UnixRights(int(f.Fd())), nil); err != nil { t.Fatal(err) }
	var ack [1]byte
	if n, err := c.Read(ack[:]); err != nil || n != 1 || ack[0] != 1 { t.Fatalf("ack=%v n=%d err=%v", ack,n,err) }
}

func TestSocketProtectParallelAndRejected(t *testing.T) {
	path := filepath.Join(t.TempDir(), "protect")
	f := protectTestFile(t)
	l, err := startSocketProtectServer(path, func(fd int) error {
		var st syscall.Stat_t
		return syscall.Fstat(fd, &st)
	})
	if err != nil { t.Fatal(err) }
	var wg sync.WaitGroup
	for i:=0;i<32;i++ {
		wg.Add(1)
		go func(){defer wg.Done(); if err:=sendFdToProtect(int(f.Fd()),path);err!=nil{t.Error(err)}}()
	}
	wg.Wait()
	if err:=l.Close();err!=nil{t.Fatal(err)}
	if err:=sendFdToProtect(int(f.Fd()),path);!errors.Is(err,syscall.ENOENT){t.Fatalf("missing listener: %v",err)}
	l,err=startSocketProtectServer(path,func(int)error{return errors.New("rejected")})
	if err!=nil{t.Fatal(err)}
	defer l.Close()
	if err:=sendFdToProtect(int(f.Fd()),path);err==nil{t.Fatal("rejected protect acknowledged as successful")}
}

func TestSocketProtectRejectsMultipleFDs(t *testing.T) {
	path:=filepath.Join(t.TempDir(),"protect")
	f:=protectTestFile(t)
	l,err:=startSocketProtectServer(path,func(int)error{t.Error("invalid descriptor count accepted");return nil})
	if err!=nil{t.Fatal(err)}
	defer l.Close()
	c,err:=net.DialUnix("unix",nil,&net.UnixAddr{Name:path,Net:"unix"})
	if err!=nil{t.Fatal(err)}
	defer c.Close()
	_ = c.SetDeadline(time.Now().Add(2*time.Second))
	if _,_,err:=c.WriteMsgUnix([]byte{1},syscall.UnixRights(int(f.Fd()),int(f.Fd())),nil);err!=nil{t.Fatal(err)}
	var ack [1]byte
	if n,err:=c.Read(ack[:]);err!=nil||n!=1||ack[0]!=0{t.Fatalf("ack=%v n=%d err=%v",ack,n,err)}
}
