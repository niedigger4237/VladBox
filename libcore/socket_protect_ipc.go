package libcore

import (
	"errors"
	"fmt"
	"io"
	"net"
	"os"
	"syscall"
	"time"
)

const socketProtectTimeout = time.Second

// startSocketProtectServer owns the existing private pathname and wire format.
// UnixConn's ReadMsgUnix waits through the runtime poller instead of performing
// an unchecked non-blocking recvmsg against a Go-managed descriptor.
func startSocketProtectServer(path string, protect func(int) error) (*net.UnixListener, error) {
	if err := os.Remove(path); err != nil && !errors.Is(err, os.ErrNotExist) {
		return nil, err
	}
	l, err := net.ListenUnix("unix", &net.UnixAddr{Name: path, Net: "unix"})
	if err != nil { return nil, err }
	if err := os.Chmod(path, 0600); err != nil {
		_ = l.Close()
		return nil, err
	}
	go func() {
		for {
			c, err := l.AcceptUnix()
			if err != nil { return }
			go handleSocketProtect(c, protect)
		}
	}()
	return l, nil
}

func handleSocketProtect(c *net.UnixConn, protect func(int) error) {
	defer c.Close()
	if err := c.SetDeadline(time.Now().Add(socketProtectTimeout)); err != nil { return }
	data := make([]byte, 1)
	oob := make([]byte, syscall.CmsgSpace(16*4))
	n, oobn, flags, _, err := c.ReadMsgUnix(data, oob)
	if err != nil { return }
	msgs, parseErr := syscall.ParseSocketControlMessage(oob[:oobn])
	var fds []int
	for _, msg := range msgs {
		rights, rightsErr := syscall.ParseUnixRights(&msg)
		if rightsErr != nil { parseErr = rightsErr; continue }
		for _, fd := range rights {
			syscall.CloseOnExec(fd)
			fds = append(fds, fd)
		}
	}
	defer func() { for _, fd := range fds { _ = syscall.Close(fd) } }()
	ack := byte(0)
	if n == 1 && flags & syscall.MSG_CTRUNC == 0 && parseErr == nil && len(fds) == 1 && protect != nil {
		if protect(fds[0]) == nil { ack = 1 }
	}
	_, _ = c.Write([]byte{ack})
}

func sendFdToProtect(fd int, path string) error {
	conn, err := net.DialTimeout("unix", path, socketProtectTimeout)
	if err != nil { return fmt.Errorf("connect protect server: %w", err) }
	defer conn.Close()
	c := conn.(*net.UnixConn)
	if err := c.SetDeadline(time.Now().Add(socketProtectTimeout)); err != nil { return err }
	rights := syscall.UnixRights(fd)
	n, oobn, err := c.WriteMsgUnix([]byte{1}, rights, nil)
	if err != nil { return fmt.Errorf("send protect fd: %w", err) }
	if n != 1 || oobn != len(rights) { return io.ErrShortWrite }
	var ack [1]byte
	if _, err := io.ReadFull(c, ack[:]); err != nil { return fmt.Errorf("receive protect result: %w", err) }
	if ack[0] != 1 { return errors.New("socket protection rejected") }
	return nil
}
