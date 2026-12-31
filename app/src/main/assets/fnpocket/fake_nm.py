#!/usr/bin/env python3
import os, sys, socket, struct, fcntl, uuid
import dbus, dbus.service, dbus.mainloop.glib
from dbus.mainloop.glib import DBusGMainLoop

IFACE = os.environ.get('FNPOCKET_NET_IFACE') or ''
GATEWAY = ''
IP = '127.0.0.1'
PREFIX = 8
MAC = '00:00:00:00:00:00'
DNS = ['223.5.5.5']

def iface_addrs(name):
    s = socket.socket(socket.AF_INET, socket.SOCK_DGRAM)
    try:
        ip = socket.inet_ntoa(fcntl.ioctl(s.fileno(), 0x8915, struct.pack('256s', name.encode()))[20:24])
        mask = socket.inet_ntoa(fcntl.ioctl(s.fileno(), 0x891b, struct.pack('256s', name.encode()))[20:24])
        return ip, mask
    except Exception:
        return None, None
    finally:
        s.close()

def mask_to_prefix(mask):
    return sum(bin(int(x)).count('1') for x in mask.split('.'))

def detect():
    global IFACE, IP, PREFIX, MAC, GATEWAY, DNS
    cands = [n for n in sorted(os.listdir('/sys/class/net')) if n != 'lo' and not n.startswith(('docker','veth','br-','virbr','tun','tap'))]
    cands.sort(key=lambda n: 0 if n in ('wlan0','eth0') else 1)
    if IFACE and IFACE in cands:
        cands = [IFACE] + [c for c in cands if c != IFACE]
    for n in cands:
        ip, mask = iface_addrs(n)
        if ip and not ip.startswith('127.'):
            IFACE = n; IP = ip; PREFIX = mask_to_prefix(mask)
            try: MAC = open('/sys/class/net/%s/address' % n).read().strip()
            except Exception: pass
            break
    if not IFACE and cands:
        IFACE = cands[0]
    try:
        for line in open('/proc/net/route').read().splitlines()[1:]:
            f = line.split()
            if f[0] == IFACE and f[1] == '00000000':
                GATEWAY = socket.inet_ntoa(struct.pack('<L', int(f[2], 16)))
                break
    except Exception:
        pass
    try:
        for line in open('/etc/resolv.conf'):
            if line.startswith('nameserver'):
                DNS = [line.split()[1]]
                break
    except Exception:
        pass

detect()
CONN_PATH = '/org/freedesktop/NetworkManager/Settings/1'
DEV_PATH = '/org/freedesktop/NetworkManager/Devices/1'
ACT_PATH = '/org/freedesktop/NetworkManager/ActiveConnection/1'
IP4_PATH = '/org/freedesktop/NetworkManager/IP4Config/1'
UUID = str(uuid.uuid5(uuid.NAMESPACE_DNS, 'fnpocket.local'))

def ip2int(s):
    return struct.unpack('>I', socket.inet_aton(s))[0]

class PropsObj(dbus.service.Object):
    IFACE = ''
    PROPS = {}
    def get_props(self):
        return self.PROPS
    def _log(self, msg):
        try:
            open('/var/log/fake_nm.calls','a').write(msg + '\n')
        except Exception: pass
    @dbus.service.method('org.freedesktop.DBus.Properties', in_signature='ss', out_signature='v')
    def Get(self, iface, prop):
        self._log('Get %s %s.%s' % (getattr(self, '_object_path', '?'), iface, prop))
        p = self.get_props()
        if prop in p: return p[prop]
        raise dbus.exceptions.DBusException('No such property ' + prop)
    @dbus.service.method('org.freedesktop.DBus.Properties', in_signature='ss', out_signature='v')
    def GetProperty(self, iface, prop):
        return self.Get(iface, prop)
    @dbus.service.method('org.freedesktop.DBus.Properties', in_signature='s', out_signature='a{sv}')
    def GetAll(self, iface):
        self._log('GetAll %s %s' % (getattr(self, '_object_path', '?'), iface))
        return dbus.Dictionary(self.get_props(), signature='sv')
    @dbus.service.method('org.freedesktop.DBus.Properties', in_signature='ssv', out_signature='')
    def Set(self, iface, prop, value):
        pass

class Root(PropsObj):
    @property
    def PROPS(self):
        return {
            'Version': dbus.String('1.42.4'),
            'State': dbus.UInt32(70),
            'Startup': dbus.Boolean(False),
            'NetworkingEnabled': dbus.Boolean(True),
            'WirelessEnabled': dbus.Boolean(True),
            'WirelessHardwareEnabled': dbus.Boolean(True),
            'WwanEnabled': dbus.Boolean(False),
            'WwanHardwareEnabled': dbus.Boolean(False),
            'ActiveConnections': dbus.Array([ACT_PATH], signature='o'),
            'Devices': dbus.Array([DEV_PATH], signature='o'),
            'Checkpoints': dbus.Array([], signature='o'),
            'Metered': dbus.UInt32(2),
            'PrimaryConnection': dbus.ObjectPath(ACT_PATH),
            'PrimaryConnectionType': dbus.String('802-3-ethernet'),
            'RadioFlags': dbus.UInt32(0),
            'Connectivity': dbus.UInt32(4),
            'GlobalDnsConfiguration': dbus.Dictionary({}, signature='sv'),
            'Capabilities': dbus.Array([dbus.UInt32(1)], signature='u'),
            'Permissions': dbus.Dictionary({
                'org.freedesktop.NetworkManager.enable-disable-network': 'yes',
                'org.freedesktop.NetworkManager.enable-disable-wifi': 'yes',
                'org.freedesktop.NetworkManager.settings.modify.system': 'yes',
                'org.freedesktop.NetworkManager.network-control': 'yes',
            }, signature='ss'),
        }
    @dbus.service.method('org.freedesktop.NetworkManager', in_signature='', out_signature='a{ss}')
    def GetPermissions(self): return self.PROPS['Permissions']
    @dbus.service.method('org.freedesktop.NetworkManager', in_signature='', out_signature='u')
    def CheckConnectivity(self): return dbus.UInt32(4)
    @dbus.service.method('org.freedesktop.NetworkManager', in_signature='s', out_signature='o')
    def GetDeviceByIpIface(self, iface): return dbus.ObjectPath(DEV_PATH)
    @dbus.service.method('org.freedesktop.NetworkManager', in_signature='ooo', out_signature='o')
    def ActivateConnection(self, c, d, s): return dbus.ObjectPath(ACT_PATH)
    @dbus.service.method('org.freedesktop.NetworkManager', in_signature='', out_signature='')
    def Reload(self): pass
    @dbus.service.method('org.freedesktop.NetworkManager', in_signature='b', out_signature='')
    def Enable(self, en): pass
    @dbus.service.method('org.freedesktop.NetworkManager', in_signature='b', out_signature='')
    def Sleep(self, s): pass

class Device(PropsObj):
    @property
    def PROPS(self):
        return {
            'DeviceType': dbus.UInt32(1),
            'Interface': dbus.String(IFACE),
            'IpInterface': dbus.String(IFACE),
            'Driver': dbus.String('fnpocket'),
            'DriverVersion': dbus.String('1.0'),
            'FirmwareMissing': dbus.Boolean(False),
            'FirmwareVersion': dbus.String(''),
            'Capabilities': dbus.UInt32(1),
            'Ip4Config': dbus.ObjectPath(IP4_PATH),
            'Dhcp4Config': dbus.ObjectPath('/'),
            'Ip6Config': dbus.ObjectPath('/'),
            'State': dbus.UInt32(100),
            'StateReason': dbus.Struct((dbus.UInt32(100), dbus.UInt32(0)), signature='uu'),
            'ActiveConnection': dbus.ObjectPath(ACT_PATH),
            'AvailableConnections': dbus.Array([CONN_PATH], signature='o'),
            'Autoconnect': dbus.Boolean(True),
            'Fake': dbus.Boolean(False),
            'Managed': dbus.Boolean(True),
            'Udi': dbus.String('/sys/devices/virtual/net/' + IFACE),
            'Path': dbus.String(''),
            'HwAddress': dbus.String(MAC),
            'Mtu': dbus.UInt32(1500),
            'Metered': dbus.UInt32(2),
            'LldpNeighbors': dbus.Array([], signature='aa{sv}'),
            'Real': dbus.Boolean(True),
            'Ports': dbus.Array([], signature='o'),
        }
    @dbus.service.method('org.freedesktop.NetworkManager.Device', in_signature='', out_signature='')
    def Disconnect(self): pass

class IP4Config(PropsObj):
    @property
    def PROPS(self):
        gw = GATEWAY or ''
        route_data = []
        routes = []
        if gw:
            route_data.append(dbus.Dictionary({'dest': '0.0.0.0', 'prefix': dbus.UInt32(0), 'next-hop': gw, 'metric': dbus.UInt32(100)}, signature='sv'))
            routes.append(dbus.Array([dbus.UInt32(0), dbus.UInt32(0), dbus.UInt32(ip2int(gw)), dbus.UInt32(100)], signature='u'))
        return {
            'AddressData': dbus.Array([dbus.Dictionary({'address': IP, 'prefix': dbus.UInt32(PREFIX)}, signature='sv')], signature='a{sv}'),
            'Addresses': dbus.Array([dbus.Array([dbus.UInt32(ip2int(IP)), dbus.UInt32(PREFIX)], signature='u')], signature='au'),
            'Gateway': dbus.String(gw),
            'RouteData': dbus.Array(route_data, signature='a{sv}'),
            'Routes': dbus.Array(routes, signature='au'),
            'NameserverData': dbus.Array([dbus.Dictionary({'address': d, 'port': dbus.UInt32(0)}, signature='sv') for d in DNS], signature='a{sv}'),
            'Nameservers': dbus.Array([dbus.UInt32(ip2int(d)) for d in DNS if d], signature='u'),
            'Domains': dbus.Array([], signature='s'),
            'Searches': dbus.Array([], signature='s'),
            'WinsServersData': dbus.Array([], signature='a{sv}'),
            'WinsServers': dbus.Array([], signature='u'),
            'Options': dbus.Dictionary({}, signature='sv'),
        }

class ActiveConnection(PropsObj):
    @property
    def PROPS(self):
        return {
            'Connection': dbus.ObjectPath(CONN_PATH),
            'SpecificObject': dbus.ObjectPath('/'),
            'Id': dbus.String('fnOS Network'),
            'Uuid': dbus.String(UUID),
            'Type': dbus.String('802-3-ethernet'),
            'Vpn': dbus.Boolean(False),
            'Devices': dbus.Array([DEV_PATH], signature='o'),
            'State': dbus.UInt32(2),
            'StateFlags': dbus.UInt32(108),
            'Default': dbus.Boolean(True),
            'Default6': dbus.Boolean(False),
            'Ip4Config': dbus.ObjectPath(IP4_PATH),
            'Dhcp4Config': dbus.ObjectPath('/'),
            'Ip6Config': dbus.ObjectPath('/'),
            'Master': dbus.ObjectPath('/'),
            'VpnState': dbus.UInt32(0),
            'VersionId': dbus.String(UUID),
        }

class Connection(PropsObj):
    @property
    def PROPS(self):
        return {'Unsaved': dbus.Boolean(False), 'Flags': dbus.UInt32(0), 'Filename': dbus.String('')}
    def settings(self):
        return dbus.Dictionary({
            'connection': dbus.Dictionary({'id': 'fnOS Network', 'uuid': UUID, 'type': '802-3-ethernet', 'autoconnect': dbus.Boolean(True)}, signature='sv'),
            'ipv4': dbus.Dictionary({'method': 'auto'}, signature='sv'),
            'ipv6': dbus.Dictionary({'method': 'ignore'}, signature='sv'),
            '802-3-ethernet': dbus.Dictionary({}, signature='sv'),
        }, signature='sa{sv}')
    @dbus.service.method('org.freedesktop.NetworkManager.Settings.Connection', in_signature='', out_signature='a{sa{sv}}')
    def GetSettings(self): return self.settings()
    @dbus.service.method('org.freedesktop.NetworkManager.Settings.Connection', in_signature='s', out_signature='a{sa{sv}}')
    def GetSecrets(self, s): return dbus.Dictionary({}, signature='sa{sv}')
    @dbus.service.method('org.freedesktop.NetworkManager.Settings.Connection', in_signature='a{sa{sv}}', out_signature='')
    def Update(self, s): pass
    @dbus.service.method('org.freedesktop.NetworkManager.Settings.Connection', in_signature='', out_signature='')
    def Delete(self): pass

class Settings(PropsObj):
    @property
    def PROPS(self):
        return {
            'Connections': dbus.Array([CONN_PATH], signature='o'),
            'Hostname': dbus.String(socket.gethostname()),
            'CanModify': dbus.Boolean(True),
        }
    @dbus.service.method('org.freedesktop.NetworkManager.Settings', in_signature='', out_signature='ao')
    def ListConnections(self): return dbus.Array([CONN_PATH], signature='o')
    @dbus.service.method('org.freedesktop.NetworkManager.Settings', in_signature='s', out_signature='o')
    def GetConnectionByUuid(self, u): return dbus.ObjectPath(CONN_PATH)
    @dbus.service.method('org.freedesktop.NetworkManager.Settings', in_signature='', out_signature='a{ss}')
    def GetPermissions(self): return Root.PROPS['Permissions']
    @dbus.service.method('org.freedesktop.NetworkManager.Settings', in_signature='', out_signature='')
    def ReloadConnections(self): pass
    @dbus.service.method('org.freedesktop.NetworkManager.Settings', in_signature='s', out_signature='')
    def SaveHostname(self, h): pass


class ObjectManager(dbus.service.Object):
    @dbus.service.method('org.freedesktop.DBus.ObjectManager', in_signature='', out_signature='a{oa{sa{sv}}}')
    def GetManagedObjects(self):
        open('/var/log/fake_nm.calls','a').write('GetManagedObjects\n')
        global _ROOT, _DEV, _IP4, _ACT, _CONN, _SETTINGS
        def iface_props(obj, iface):
            return dbus.Dictionary(obj.get_props(), signature='sv')
        objs = dbus.Dictionary({}, signature='oa{sa{sv}}')
        objs[dbus.ObjectPath('/org/freedesktop/NetworkManager')] = dbus.Dictionary({
            'org.freedesktop.NetworkManager': iface_props(_ROOT, 'org.freedesktop.NetworkManager'),
        }, signature='sa{sv}')
        dev_ifaces = {'org.freedesktop.NetworkManager.Device': iface_props(_DEV, 'org.freedesktop.NetworkManager.Device')}
        dev_ifaces['org.freedesktop.NetworkManager.Device.Wired'] = dbus.Dictionary({
            'HwAddress': dbus.String(MAC), 'PermHwAddress': dbus.String(MAC),
            'Carrier': dbus.Boolean(True), 'Speed': dbus.UInt32(1000),
            'S390Subchannels': dbus.Array([], signature='s'),
        }, signature='sv')
        if os.environ.get('FNPOCKET_NET_WIFI') == '1':
            dev_ifaces['org.freedesktop.NetworkManager.Device.Wireless'] = dbus.Dictionary({
                'HwAddress': dbus.String(MAC), 'PermHwAddress': dbus.String(MAC),
                'ActiveAccessPoint': dbus.ObjectPath('/'), 'AccessPoints': dbus.Array([], signature='o'),
                'Mode': dbus.UInt32(2), 'Bitrate': dbus.UInt32(54000), 'LastScan': dbus.Int64(-1),
            }, signature='sv')
        objs[dbus.ObjectPath(DEV_PATH)] = dbus.Dictionary(dev_ifaces, signature='sa{sv}')
        objs[dbus.ObjectPath(IP4_PATH)] = dbus.Dictionary({
            'org.freedesktop.NetworkManager.IP4Config': iface_props(_IP4, 'org.freedesktop.NetworkManager.IP4Config'),
        }, signature='sa{sv}')
        objs[dbus.ObjectPath(ACT_PATH)] = dbus.Dictionary({
            'org.freedesktop.NetworkManager.Connection.Active': iface_props(_ACT, 'org.freedesktop.NetworkManager.Connection.Active'),
        }, signature='sa{sv}')
        objs[dbus.ObjectPath('/org/freedesktop/NetworkManager/Settings')] = dbus.Dictionary({
            'org.freedesktop.NetworkManager.Settings': iface_props(_SETTINGS, 'org.freedesktop.NetworkManager.Settings'),
        }, signature='sa{sv}')
        objs[dbus.ObjectPath(CONN_PATH)] = dbus.Dictionary({
            'org.freedesktop.NetworkManager.Settings.Connection': iface_props(_CONN, 'org.freedesktop.NetworkManager.Settings.Connection'),
        }, signature='sa{sv}')
        return objs

def main():
    DBusGMainLoop(set_as_default=True)
    bus = dbus.SystemBus()
    name = dbus.service.BusName('org.freedesktop.NetworkManager', bus)
    global _ROOT, _DEV, _IP4, _ACT, _CONN, _SETTINGS
    _ROOT = root = Root(bus, '/org/freedesktop/NetworkManager')
    _DEV = dev = Device(bus, DEV_PATH)
    _IP4 = ip4 = IP4Config(bus, IP4_PATH)
    _ACT = act = ActiveConnection(bus, ACT_PATH)
    _CONN = conn = Connection(bus, CONN_PATH)
    _SETTINGS = st = Settings(bus, '/org/freedesktop/NetworkManager/Settings')
    om1 = ObjectManager(bus, '/org/freedesktop')
    open('/var/log/fake_nm.log', 'w').write('iface=%s ip=%s/%d gw=%s mac=%s\n' % (IFACE, IP, PREFIX, GATEWAY, MAC))
    import ctypes
    glib = ctypes.CDLL('libglib-2.0.so.0')
    glib.g_main_loop_new.restype = ctypes.c_void_p
    glib.g_main_loop_new.argtypes = [ctypes.c_void_p, ctypes.c_int]
    glib.g_main_loop_run.argtypes = [ctypes.c_void_p]
    loop = glib.g_main_loop_new(None, 0)
    glib.g_main_loop_run(loop)

if __name__ == '__main__':
    main()
