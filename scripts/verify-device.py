#!/usr/bin/env python3
"""Exercise the installed debug app against real eBPF events, without injecting records."""
import argparse
import json
from pathlib import Path
import re
import subprocess
import time

p = argparse.ArgumentParser()
p.add_argument('--serial', required=True)
p.add_argument('--background', action='store_true')
p.add_argument('--screen-off', action='store_true')
p.add_argument('--evidence', type=Path)
a = p.parse_args()
def adb(*args):
    return subprocess.check_output(['adb', '-s', a.serial, *args], text=True)
def action(name):
    return adb('shell', 'am', 'broadcast', '--receiver-foreground', '-n', 'dev.netguard/.RootDiagnosticReceiver', '-a', 'dev.netguard.' + name)
def snapshot():
    action('STATE')
    status = adb('shell', 'run-as', 'dev.netguard', 'cat', 'files/capture-status.txt')
    data = json.loads(adb('shell', 'run-as', 'dev.netguard', 'cat', 'files/capture-state.json'))
    return status, data
adb('shell', 'input', 'keyevent', 'KEYCODE_WAKEUP')
adb('shell', 'wm', 'dismiss-keyguard')
adb('shell', 'am', 'start', '-W', '-n', 'dev.netguard/.MainActivity')
status, previous = snapshot()
if not status.startswith(('RUNNING', 'STARTING')):
    action('START')
for _ in range(20):
    status, previous = snapshot()
    if status.startswith('RUNNING'):
        break
    if status.startswith('ERROR'):
        raise SystemExit(status)
    time.sleep(1)
else:
    raise SystemExit('Native capture did not become ready')
if previous.get('targetPackage') not in ('', None, 'dev.netguard'):
    raise SystemExit('自检前请停止抓包，选择全部应用或 NetGuard，再运行此脚本')
old = {e['path'] for e in previous['events'] if 'netguard-' in e['path']}
if a.background or a.screen_off:
    adb('shell', 'input', 'keyevent', 'KEYCODE_HOME')
if a.screen_off:
    adb('shell', 'input', 'keyevent', 'KEYCODE_SLEEP')
    time.sleep(15)
try:
    action('TEST_REQUEST')
    for _ in range(20):
        status, data = snapshot()
        request = next((e for e in data['events'] if 'netguard-' in e['path'] and e['path'] not in old), None)
        if request:
            follow = [e for e in data['events'] if e['id'] >= request['id'] and e['pid'] == request['pid'] and e.get('connectionId') == request.get('connectionId')]
            body = ''.join(e['response'] for e in follow)
            if 'HTTP/1.1 200' in body and 'Example Domain' in body:
                break
        time.sleep(1)
    else:
        raise SystemExit('Real request and HTTP 200 response body were not both captured\n' + status[:500])
    assert data['mode'] == 'ECAPTURE'
    assert request['host'] == 'example.com' and not request['demo']
    print('PASS: native eBPF request + HTTP 200 + Example Domain response body')
    print('PID:', request['pid'], 'path:', request['path'])
    print('background:', a.background, 'screen_off:', a.screen_off)
    if a.evidence:
        # Only retain the public self-test traffic, excluding all other applications.
        data['events'] = follow
        data['verifiedBackground'] = a.background
        data['verifiedScreenOff'] = a.screen_off
        a.evidence.parent.mkdir(parents=True, exist_ok=True)
        a.evidence.write_text(json.dumps(data, ensure_ascii=False, indent=2) + '\n')
finally:
    if a.screen_off:
        adb('shell', 'input', 'keyevent', 'KEYCODE_WAKEUP')
    adb('shell', 'am', 'start', '-W', '-n', 'dev.netguard/.MainActivity')
