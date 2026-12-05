// Command watch opens a control-only MISS session to a Xiaomi camera and prints
// everything the camera sends on the command channel. It is a diagnostic for
// finding out whether a camera publishes a particular event (for example the
// C700 baby-cry event siid=8, eiid=7) over the local P2P connection.
//
// It never starts video. The camera may still send motor/event messages on its
// own; if it sends nothing, the event is not available locally.
package main

import (
	"bufio"
	"encoding/hex"
	"encoding/json"
	"flag"
	"fmt"
	"net"
	"os"
	"path/filepath"
	"strings"
	"time"

	"github.com/agustincantero/mxiang-camera-viewer/bridge/internal/cloud"
	"github.com/agustincantero/mxiang-camera-viewer/bridge/internal/lan"
	"github.com/agustincantero/mxiang-camera-viewer/bridge/internal/miss"
)

type savedState struct {
	UserID string `json:"user_id"`
	Region string `json:"region"`
	Token  string `json:"token"`
}

func main() {
	user := flag.String("user", "", "Xiaomi account (phone/email/ID)")
	pass := flag.String("pass", "", "Xiaomi password")
	region := flag.String("region", "cn", "cloud region: cn, de, i2, ru, sg, us")
	did := flag.String("did", "", "camera DID (omit to list cameras)")
	name := flag.String("name", "", "camera name, if -did is omitted")
	ip := flag.String("ip", "", "camera LAN IP (override the cloud address)")
	list := flag.Bool("list", false, "list cameras and exit")
	minutes := flag.Int("minutes", 0, "stop after N minutes (0 = run until Ctrl+C)")
	statePath := flag.String("state", "watch_state.json", "saved login state")
	flag.Parse()

	state := loadState(*statePath)
	registry := cloud.NewRegistry()
	var account *cloud.Account

	if state.Token != "" {
		acc, err := registry.Restore(state.UserID, state.Region, state.Token)
		if err == nil {
			account = acc
			fmt.Println("restored saved login for", acc.UserID)
		} else {
			fmt.Println("saved login is no longer valid:", err)
		}
	}

	if account == nil {
		if *user == "" {
			fmt.Println("no saved login; pass -user once")
			os.Exit(2)
		}
		if *pass == "" {
			fmt.Print("Xiaomi password: ")
			*pass = readLine()
		}
		if *pass == "" {
			fmt.Println("password is required")
			os.Exit(2)
		}
		if err := login(registry, *user, *pass); err != nil {
			fmt.Println("login failed:", err)
			os.Exit(1)
		}
		acc, err := registry.CompletePending(*region)
		if err != nil {
			fmt.Println("complete login:", err)
			os.Exit(1)
		}
		account = acc
		saveState(*statePath, savedState{UserID: acc.UserID, Region: acc.Region, Token: acc.Token})
		fmt.Println("login ok; state saved to", *statePath)
	} else {
		saveState(*statePath, savedState{UserID: account.UserID, Region: account.Region, Token: account.Token})
	}

	devices, err := account.Devices()
	if err != nil {
		fmt.Println("device list:", err)
		os.Exit(1)
	}
	if len(devices) == 0 {
		fmt.Println("no cameras on this account")
		return
	}
	if *list || (*did == "" && *name == "") {
		fmt.Printf("%-14s %-30s %-28s %s\n", "DID", "NAME", "MODEL", "IP")
		for _, d := range devices {
			fmt.Printf("%-14s %-30s %-28s %s\n", d.Did, d.Name, d.Model, d.IP)
		}
		return
	}

	var device *cloud.Device
	for _, d := range devices {
		if (*did != "" && d.Did == *did) || (*name != "" && strings.EqualFold(d.Name, *name)) {
			device = d
			break
		}
	}
	if device == nil {
		fmt.Println("camera not found; run with -list")
		os.Exit(1)
	}

	host := device.IP
	if *ip != "" {
		host = *ip
	} else if host == "" || host == "0.0.0.0" {
		fmt.Println("cloud has no LAN address; searching by MAC")
		found, err := lan.Find(net.ParseIP(device.IP), device.MAC, 8*time.Second)
		if err != nil {
			fmt.Println("LAN search failed:", err)
			os.Exit(1)
		}
		host = found.String()
	}
	if host == "" || host == "0.0.0.0" {
		fmt.Println("no camera address; pass -ip")
		os.Exit(1)
	}

	fmt.Printf("watching %s (%s, %s) at %s\n", device.Name, device.Did, device.Model, host)
	watch(account, device, host, *minutes)
}

func login(registry *cloud.Registry, user, pass string) error {
	err := registry.BeginLogin(user, pass)
	for err != nil {
		loginErr, ok := err.(*cloud.LoginError)
		if !ok {
			return err
		}
		if len(loginErr.Captcha) > 0 {
			path := "captcha.jpg"
			_ = os.WriteFile(path, loginErr.Captcha, 0600)
			fmt.Println("captcha saved to", path)
			fmt.Print("captcha code: ")
			code := readLine()
			err = registry.SubmitCaptcha(code)
			continue
		}
		if loginErr.VerifyPhone != "" || loginErr.VerifyEmail != "" {
			target := loginErr.VerifyPhone
			if target == "" {
				target = loginErr.VerifyEmail
			}
			fmt.Println("verification code sent to", target)
			fmt.Print("verification code: ")
			code := readLine()
			err = registry.SubmitVerify(code)
			continue
		}
		return err
	}
	return nil
}

func watch(account *cloud.Account, device *cloud.Device, host string, minutes int) {
	deadline := time.Time{}
	if minutes > 0 {
		deadline = time.Now().Add(time.Duration(minutes) * time.Minute)
	}

	for {
		if !deadline.IsZero() && time.Now().After(deadline) {
			fmt.Println("watch time is over")
			return
		}
		session, err := account.MissVendor(device.Did)
		if err != nil {
			fmt.Println("miss session:", err)
			time.Sleep(5 * time.Second)
			continue
		}
		client, err := miss.Dial(miss.Config{
			Host:          host,
			Model:         device.Model,
			DevicePublic:  session.DevicePublic,
			ClientPublic:  session.ClientPublic,
			ClientPrivate: session.ClientPrivate,
			Sign:          session.Sign,
		})
		if err != nil {
			fmt.Println("connect:", err)
			time.Sleep(5 * time.Second)
			continue
		}

		fmt.Println("connected; waiting for unsolicited command-channel messages")
		// Ask for device info once: it proves the command channel works and gives
		// the camera a known command to answer.
		_ = client.DeviceInfo()

		type readResult struct {
			cmd  uint32
			data []byte
			err  error
		}
		messages := make(chan readResult, 8)
		go func() {
			for {
				cmd, data, err := client.ReadCommandReply()
				select {
				case messages <- readResult{cmd: cmd, data: data, err: err}:
				default:
				}
				if err != nil {
					return
				}
			}
		}()

		lastLog := time.Now()
		stopped := false
		for !stopped {
			select {
			case message := <-messages:
				if message.err != nil {
					fmt.Println("read:", message.err)
					stopped = true
					continue
				}
				inner, body, unwrapErr := client.UnwrapReply(message.cmd, message.data)
				if unwrapErr != nil {
					fmt.Printf("%s cmd=%#x raw=%s\n", time.Now().Format("15:04:05"), message.cmd, hex.EncodeToString(message.data))
					continue
				}
				printMessage(inner, body)
				lastLog = time.Now()
			case <-time.After(time.Second):
				if time.Since(lastLog) > 30*time.Second {
					fmt.Println(time.Now().Format("15:04:05"), "waiting...")
					lastLog = time.Now()
				}
				if !deadline.IsZero() && time.Now().After(deadline) {
					_ = client.Close()
					fmt.Println("watch time is over")
					return
				}
			}
		}
		_ = client.Close()
		time.Sleep(5 * time.Second)
	}
}

func printMessage(cmd uint32, body []byte) {
	text := string(body)
	fmt.Printf("%s cmd=%#x %s\n", time.Now().Format("15:04:05"), cmd, printable(text))
	if strings.Contains(text, "event_occured") {
		var msg struct {
			Params struct {
				Did  string `json:"did"`
				Siid int    `json:"siid"`
				Eiid int    `json:"eiid"`
			} `json:"params"`
		}
		if json.Unmarshal(body, &msg) == nil {
			kind := ""
			if msg.Params.Siid == 8 && msg.Params.Eiid == 7 {
				kind = " *** BABY CRY 8/7 ***"
			}
			fmt.Printf("  EVENT did=%s siid=%d eiid=%d%s\n", msg.Params.Did, msg.Params.Siid, msg.Params.Eiid, kind)
		}
	}
}

func printable(s string) string {
	var b strings.Builder
	for _, r := range s {
		if r == '\n' || r == '\r' || r == '\t' || (r >= 32 && r < 127) || r > 127 {
			b.WriteRune(r)
		} else {
			b.WriteByte('.')
		}
	}
	return b.String()
}

func readLine() string {
	line, _ := bufio.NewReader(os.Stdin).ReadString('\n')
	return strings.TrimSpace(line)
}

func loadState(path string) savedState {
	var state savedState
	data, err := os.ReadFile(path)
	if err == nil {
		_ = json.Unmarshal(data, &state)
	}
	return state
}

func saveState(path string, state savedState) {
	data, _ := json.MarshalIndent(state, "", "  ")
	_ = os.WriteFile(path, data, 0600)
	_ = os.Chmod(filepath.Clean(path), 0600)
}
