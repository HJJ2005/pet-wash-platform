"""Windows isolated integration stack. Requires Python 3.11+, HTTPX and local distributions."""

import argparse
import ctypes
import hashlib
import json
import os
from pathlib import Path
import secrets
import shutil
import socket
import subprocess
import sys
import time
import uuid

import httpx

ROOT = Path(__file__).resolve().parents[2]
PROJECT = ROOT.parent
RUNTIME = ROOT / ".isolated"
STATE = RUNTIME / "state.json"
SCHEMA = Path(__file__).parent / "schema"
PORTS = {
    "mysql": 13306, "redis": 16379, "nacos": 18848, "nacos-grpc": 19848,
    "seata": 18091, "seata-console": 17091, "nameserver": 19876,
    "broker": 20911, "broker-fast": 20909, "broker-ha": 20912,
    "pet-gateway": 18080, "pet-user": 18081, "pet-catalog": 18082,
    "pet-order": 18084, "pet-inventory": 18085, "pet-notification": 18086,
    "pet-report": 18087, "pet-seckill": 18089, "xxl-executor": 19999,
    "assistant": 18014, "frontend": 5500,
}


def connected(port):
    with socket.socket() as sock:
        sock.settimeout(0.2)
        return sock.connect_ex(("127.0.0.1", port)) == 0


def wait_for(check, label, timeout=120):
    deadline = time.monotonic() + timeout
    while time.monotonic() < deadline:
        try:
            if check():
                print(f"READY {label}", flush=True)
                return
        except (httpx.HTTPError, OSError, ValueError):
            pass
        time.sleep(1)
    raise RuntimeError(f"Timed out waiting for {label}. Inspect {RUNTIME / 'logs'}.")


def properties(path, values):
    # Java Properties interprets backslashes as escapes; all generated paths use '/'.
    path.write_text(
        "\n".join(f"{key}={str(value).replace(chr(92), '/')}" for key, value in values.items()) + "\n",
        encoding="utf-8",
    )
    return path


def birth_time(pid):
    """Windows process creation time prevents accidentally stopping a reused PID."""
    from ctypes import wintypes
    kernel = ctypes.WinDLL("kernel32", use_last_error=True)
    kernel.OpenProcess.argtypes = [wintypes.DWORD, wintypes.BOOL, wintypes.DWORD]
    kernel.OpenProcess.restype = wintypes.HANDLE
    kernel.GetProcessTimes.argtypes = [wintypes.HANDLE] + [ctypes.POINTER(wintypes.FILETIME)] * 4
    kernel.CloseHandle.argtypes = [wintypes.HANDLE]
    handle = kernel.OpenProcess(0x1000, False, pid)
    if not handle:
        return None
    times = [wintypes.FILETIME() for _ in range(4)]
    try:
        if not kernel.GetProcessTimes(handle, *(ctypes.byref(item) for item in times)):
            return None
        return (times[0].dwHighDateTime << 32) | times[0].dwLowDateTime
    finally:
        kernel.CloseHandle(handle)


def save(state):
    STATE.write_text(json.dumps(state, indent=2), encoding="utf-8")


def native_runtime():
    """Some Windows MySQL/Redis builds cannot open a Unicode data-directory path."""
    suffix = hashlib.sha256(str(RUNTIME).encode()).hexdigest()[:12]
    alias = Path(os.environ["LOCALAPPDATA"]) / f"PetWashIntegration-{suffix}"
    if not alias.exists():
        env = os.environ.copy()
        env.update(PET_TEST_JUNCTION_PATH=str(alias), PET_TEST_JUNCTION_TARGET=str(RUNTIME))
        subprocess.run([
            "powershell", "-NoProfile", "-Command",
            "New-Item -ItemType Junction -Path $env:PET_TEST_JUNCTION_PATH "
            "-Target $env:PET_TEST_JUNCTION_TARGET | Out-Null",
        ], env=env, check=True, capture_output=True)
    if alias.resolve() != RUNTIME.resolve():
        raise RuntimeError("Native runtime alias points to a different directory.")
    return alias


def launch(state, name, args, env=None):
    for saved in reversed(state["processes"]):
        if saved["name"] == name and saved["birth"] is not None and birth_time(saved["pid"]) == saved["birth"]:
            print(f"RUNNING {name}", flush=True)
            return
    log_dir = RUNTIME / "logs"
    log_dir.mkdir(parents=True, exist_ok=True)
    with (log_dir / f"{name}.log").open("ab") as log:
        process = subprocess.Popen(
            [str(arg) for arg in args], cwd=RUNTIME, env=env,
            stdout=log, stderr=subprocess.STDOUT, creationflags=subprocess.CREATE_NO_WINDOW,
        )
    state["processes"].append({"name": name, "pid": process.pid, "birth": birth_time(process.pid)})
    save(state)
    return process


def sql(state, statement, *, password=None):
    env = os.environ.copy()
    env["MYSQL_PWD"] = state["password"] if password is None else password
    result = subprocess.run(
        [str(Path(state["mysql_home"]) / "bin/mysql.exe"), "--no-defaults",
         "--protocol=tcp", "--host=127.0.0.1", f"--port={PORTS['mysql']}", "--user=root",
         "--default-character-set=utf8mb4", "--batch", "--skip-column-names"],
        input=statement, encoding="utf-8", capture_output=True, env=env, timeout=60,
    )
    if result.returncode:
        # Statement text may contain credentials; never include it in exceptions.
        raise RuntimeError(f"Isolated SQL failed: {result.stderr[:500]}")
    return result.stdout.strip()


def load_state():
    state = json.loads(STATE.read_text(encoding="utf-8"))
    if Path(state["runtime"]).resolve() != RUNTIME.resolve():
        raise RuntimeError("Runtime path mismatch.")
    return state


def load_verified():
    state = load_state()
    identity = sql(state, "SELECT identity FROM pet_test_meta.environment LIMIT 1")
    if identity != state["identity"]:
        raise RuntimeError("Database identity mismatch; refusing all test writes.")
    return state


def stop():
    if not STATE.exists():
        print("No isolated stack state.")
        return
    state = load_state()
    for process in reversed(state["processes"]):
        if process["birth"] is not None and birth_time(process["pid"]) == process["birth"]:
            # Only terminate the exact process started by this runner.
            result = subprocess.run(["taskkill", "/PID", str(process["pid"]), "/T", "/F"],
                                    capture_output=True)
            print(f"STOP {process['name']}: {result.returncode}", flush=True)
    print("Data retained. Use a new runtime directory for a fresh run.")


def start(args):
    resuming = args.action == "resume"
    if STATE.exists() and not resuming:
        raise RuntimeError("Runtime already initialized. Use status/stop; fresh runs require a new --runtime.")
    for name, port in PORTS.items():
        if connected(port) and not resuming:
            raise RuntimeError(f"Port {port} ({name}) is already occupied; refusing to reuse it.")
    homes = {name: Path(getattr(args, name)).resolve() for name in ("mysql", "redis", "nacos", "seata", "rocketmq")}
    required = [
        homes["mysql"] / "bin/mysqld.exe", homes["mysql"] / "bin/mysql.exe",
        homes["redis"] / "redis-server.exe", homes["nacos"] / "target/nacos-server.jar",
        homes["seata"] / "target/seata-server.jar", homes["rocketmq"] / "lib",
    ]
    for path in required:
        if not path.exists():
            raise RuntimeError(f"Missing dependency: {path}")
    java = shutil.which("java")
    if java is None:
        raise RuntimeError("java is missing from PATH.")
    for name in PORTS:
        (RUNTIME / name).mkdir(parents=True, exist_ok=True)
    native = native_runtime()
    state = load_state() if resuming else {
        "runtime": str(RUNTIME), "identity": uuid.uuid4().hex,
        "password": secrets.token_hex(24), "jwt": secrets.token_hex(32),
        "internal": secrets.token_hex(24), "processes": [], "mysql_home": str(homes["mysql"]),
        "ports": PORTS,
    }
    save(state)
    mysql_data = native / "mysql/data"
    initialized = None if resuming else subprocess.run(
        [str(homes["mysql"] / "bin/mysqld.exe"), "--no-defaults", "--initialize-insecure",
         f"--basedir={homes['mysql']}", f"--datadir={mysql_data}"],
        capture_output=True, timeout=120,
    )
    if initialized is not None and initialized.returncode:
        raise RuntimeError("Isolated MySQL initialization failed: " + initialized.stderr.decode(errors="replace")[-1500:])
    launch(state, "mysql", [
        homes["mysql"] / "bin/mysqld.exe", "--no-defaults", f"--basedir={homes['mysql']}",
        f"--datadir={mysql_data}", "--bind-address=127.0.0.1", f"--port={PORTS['mysql']}",
        "--console", "--mysqlx=OFF", "--character-set-server=utf8mb4", "--collation-server=utf8mb4_0900_ai_ci",
    ])
    wait_for(lambda: connected(PORTS["mysql"]), "isolated MySQL")
    if resuming:
        load_verified()
    if not resuming:
        sql(state, f"ALTER USER 'root'@'localhost' IDENTIFIED BY '{state['password']}';", password="")
        sql(state, (
            "CREATE DATABASE pet_test_meta; CREATE TABLE pet_test_meta.environment(identity VARCHAR(32) PRIMARY KEY);"
            f"INSERT INTO pet_test_meta.environment VALUES('{state['identity']}');"
        ))
        for source in sorted(SCHEMA.glob("*.sql")):
            sql(state, f"CREATE DATABASE {source.stem} CHARACTER SET utf8mb4; USE {source.stem};\n" + source.read_text(encoding="utf-8"))
        sql(state, (Path(__file__).parent / "seed.sql").read_text(encoding="utf-8"))
        sql(state, "INSERT INTO pet_order.appointment_slot_guard(slot_number) VALUES " +
            ",".join(f"({slot})" for slot in range(48)) + ";")
        sql(state, f"CREATE USER 'pet_test'@'localhost' IDENTIFIED BY '{state['password']}';" +
            "".join(f"GRANT ALL ON {db}.* TO 'pet_test'@'localhost';" for db in
                    ("pet_wash", "pet_user", "pet_inventory", "pet_order", "pet_seckill")))
    launch(state, "redis", [
        homes["redis"] / "redis-server.exe", "--bind", "127.0.0.1", "--port", PORTS["redis"],
        "--dir", native / "redis", "--save", "", "--appendonly", "no",
    ])
    wait_for(lambda: connected(PORTS["redis"]), "isolated Redis")

    (native / "nacos/conf").mkdir(parents=True, exist_ok=True)
    shutil.copyfile(homes["nacos"] / "conf/nacos-logback.xml", native / "nacos/conf/nacos-logback.xml")
    nacos_conf = properties(native / "nacos/conf/application.properties", {
        "server.port": PORTS["nacos"], "server.address": "127.0.0.1",
        "server.servlet.contextPath": "/nacos", "nacos.core.auth.enabled": "false",
        "nacos.standalone": "true", "spring.sql.init.platform": "derby",
        "server.tomcat.basedir": str(native / "nacos"),
    })
    launch(state, "nacos", [
        java, "-Xms128m", "-Xmx384m", f"-Dnacos.home={native / 'nacos'}",
        f"-Dserver.port={PORTS['nacos']}", "-Dnacos.standalone=true",
        f"-Duser.home={native / 'nacos'}", "-Dnacos.inetutils.ip-address=127.0.0.1",
        f"-Dspring.config.location=file:{nacos_conf.as_posix()}",
        "-jar", homes["nacos"] / "target/nacos-server.jar",
    ])
    with httpx.Client(timeout=5, trust_env=False) as client:
        nacos_url = f"http://127.0.0.1:{PORTS['nacos']}/nacos"
        wait_for(lambda: client.get(nacos_url + "/v1/console/health/readiness").status_code == 200, "isolated Nacos")
        namespace = client.post(nacos_url + "/v1/console/namespaces", data={
            "customNamespaceId": "isolated", "namespaceName": "isolated",
        })
        namespace.raise_for_status()
        namespaces = client.get(nacos_url + "/v1/console/namespaces")
        namespaces.raise_for_status()
        if not any(item["namespace"] == "isolated" for item in namespaces.json()["data"]):
            raise RuntimeError("Could not create isolated Nacos namespace.")

    seata_conf = properties(native / "seata.properties", {
        "server.port": PORTS["seata-console"], "server.address": "127.0.0.1",
        "spring.application.name": "seata-server", "seata.config.type": "file",
        "seata.registry.type": "file", "seata.store.mode": "file",
        "seata.store.file.dir": str(native / "seata/session"),
        "seata.security.secretKey": secrets.token_urlsafe(32),
        "seata.security.tokenValidityInMilliseconds": 1800000,
        "seata.security.ignore.urls": "/**",
        "console.user.username": "isolated", "console.user.password": state["password"],
        "logging.file.path": str(native / "logs/seata"),
    })
    launch(state, "seata", [
        java, "-Xms128m", "-Xmx256m", f"-Duser.home={native / 'seata'}",
        f"-Dloader.path={homes['seata'] / 'lib'}",
        f"-Dspring.config.location=file:{seata_conf.as_posix()}",
        "-jar", homes["seata"] / "target/seata-server.jar", "-h", "127.0.0.1", "-p", PORTS["seata"],
    ])
    mq_home = homes["rocketmq"]
    mq_classpath = str(mq_home / "lib/*")
    mq_java = [java, "-Xms128m", "-Xmx256m", f"-Duser.home={native / 'broker'}",
               f"-Drocketmq.home.dir={mq_home}", "-cp", mq_classpath]
    nameserver_conf = properties(native / "nameserver.properties", {"listenPort": PORTS["nameserver"]})
    launch(state, "nameserver", mq_java + ["org.apache.rocketmq.namesrv.NamesrvStartup", "-c", nameserver_conf])
    wait_for(lambda: connected(PORTS["nameserver"]), "isolated RocketMQ nameserver")
    broker_conf = properties(native / "broker.properties", {
        "brokerClusterName": "IsolatedCluster", "brokerName": "isolated-broker", "brokerId": 0,
        "brokerIP1": "127.0.0.1", "listenPort": PORTS["broker"],
        "namesrvAddr": f"127.0.0.1:{PORTS['nameserver']}",
        "storePathRootDir": str(native / "broker/store"),
        "storePathCommitLog": str(native / "broker/store/commitlog"),
        "autoCreateTopicEnable": "true", "brokerRole": "ASYNC_MASTER", "flushDiskType": "ASYNC_FLUSH",
        "mappedFileSizeCommitLog": 67108864, "diskMaxUsedSpaceRatio": 99,
        "timerEnable": "true", "timerMaxDelaySec": 86400, "enableControllerMode": "false",
        "haListenPort": PORTS["broker-ha"],
    })
    launch(state, "broker", mq_java + ["org.apache.rocketmq.broker.BrokerStartup", "-c", broker_conf])
    wait_for(lambda: connected(PORTS["broker"]), "isolated RocketMQ broker")
    wait_for(lambda: connected(PORTS["seata"]), "isolated Seata")

    common = {
        "server.address": "127.0.0.1", "spring.profiles.active": "isolated",
        "spring.cloud.nacos.server-addr": f"127.0.0.1:{PORTS['nacos']}",
        "spring.cloud.nacos.discovery.server-addr": f"127.0.0.1:{PORTS['nacos']}",
        "spring.cloud.nacos.discovery.namespace": "isolated",
        "spring.cloud.nacos.discovery.ip": "127.0.0.1",
        "spring.cloud.nacos.config.server-addr": f"127.0.0.1:{PORTS['nacos']}",
        "spring.cloud.nacos.config.namespace": "isolated",
        "spring.cloud.nacos.config.enabled": "true", "spring.config.import": "",
        "spring.cloud.sentinel.enabled": "false",
        "spring.datasource.driver-class-name": "com.mysql.cj.jdbc.Driver",
        "spring.datasource.username": "pet_test", "spring.datasource.password": state["password"],
        "spring.redis.host": "127.0.0.1", "spring.redis.port": PORTS["redis"], "spring.redis.database": 0,
        "pet.datasource.host": "127.0.0.1", "pet.datasource.port": PORTS["mysql"],
        "pet.datasource.username": "pet_test", "pet.datasource.password": state["password"],
        "pet.jwt.cloud-secret-key": state["jwt"],
        "rocketmq.name-server": f"127.0.0.1:{PORTS['nameserver']}",
        "seata.service.grouplist.default": f"127.0.0.1:{PORTS['seata']}",
        "pet.order.internal-token": state["internal"], "pet.seckill.internal-token": state["internal"],
        "pet.order.mock-fail-enabled": "true", "pet.seckill.reset-enabled": "false",
        "pet.order.close-delay-seconds": 1800,
        # Allow first-use class loading on the local multi-process test stack.
        "feign.client.config.default.connect-timeout": 2000,
        "feign.client.config.default.read-timeout": 15000,
        "xxl.job.admin.addresses": "", "xxl.job.executor.port": PORTS["xxl-executor"],
        "xxl.job.executor.logpath": str(native / "logs/xxl"),
        "management.endpoints.web.exposure.include": "health,info",
        "mybatis.configuration.map-underscore-to-camel-case": "true",
    }
    dbs = {"pet-user": "pet_user", "pet-catalog": "pet_wash", "pet-inventory": "pet_inventory",
           "pet-order": "pet_order", "pet-seckill": "pet_seckill", "pet-notification": "pet_order"}
    order = ["pet-user", "pet-catalog", "pet-inventory", "pet-seckill", "pet-order",
             "pet-notification", "pet-report", "pet-gateway"]
    for name in order:
        jar = ROOT / name / f"target/{name}-1.0-SNAPSHOT.jar"
        if not jar.exists():
            raise RuntimeError(f"Build first: mvn -DskipTests package. Missing {jar}")
        values = dict(common, **{"server.port": PORTS[name]})
        if name in dbs:
            values["spring.datasource.url"] = (
                f"jdbc:mysql://127.0.0.1:{PORTS['mysql']}/{dbs[name]}?"
                "useUnicode=true&characterEncoding=utf-8&serverTimezone=Asia/Shanghai&useSSL=false&allowPublicKeyRetrieval=true"
            )
        config = properties(native / f"{name}.properties", values)
        launch(state, name, [
            java, "-Xms64m", "-Xmx256m", f"-Duser.home={native / name}",
            "-jar", jar, f"--spring.config.additional-location=file:{config.as_posix()}",
        ])
        with httpx.Client(timeout=3, trust_env=False) as client:
            wait_for(lambda: client.get(f"http://127.0.0.1:{PORTS[name]}/actuator/health").status_code == 200,
                     name, timeout=150)

    ai_env = os.environ.copy()
    ai_env.update(PET_WASH_DEMO="false", PET_WASH_GATEWAY_URL=f"http://127.0.0.1:{PORTS['pet-gateway']}")
    ai_env.pop("PET_WASH_DASHSCOPE_API_KEY", None)
    launch(state, "assistant", [
        sys.executable, "-m", "uvicorn", "main:app", "--app-dir", PROJECT / "python-ai",
        "--host", "127.0.0.1", "--port", PORTS["assistant"],
    ], env=ai_env)
    frontend_env = os.environ.copy()
    frontend_env.update(PORT=str(PORTS["frontend"]), GATEWAY=f"http://127.0.0.1:{PORTS['pet-gateway']}",
                        PET_WASH_ASSISTANT_URL=f"http://127.0.0.1:{PORTS['assistant']}")
    launch(state, "frontend", [sys.executable, ROOT / "frontend/server.py"], env=frontend_env)
    wait_for(lambda: connected(PORTS["assistant"]) and connected(PORTS["frontend"]), "AI and frontend")
    load_verified()
    print(f"Isolated stack started: http://127.0.0.1:{PORTS['frontend']}", flush=True)


def main():
    global RUNTIME, STATE
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("action", choices=["start", "resume", "stop", "status"])
    parser.add_argument("--runtime", type=Path, default=RUNTIME)
    parser.add_argument("--mysql", default=os.getenv("PET_TEST_MYSQL_HOME", r"C:\Program Files\MySQL\MySQL Server 8.0"))
    parser.add_argument("--redis", default=os.getenv("PET_TEST_REDIS_HOME", r"D:\redis"))
    parser.add_argument("--nacos", default=os.getenv("PET_TEST_NACOS_HOME", r"D:\soft\nacos"))
    parser.add_argument("--seata", default=os.getenv("PET_TEST_SEATA_HOME", r"D:\soft\seata\seata"))
    parser.add_argument("--rocketmq", default=os.getenv("PET_TEST_ROCKETMQ_HOME", r"D:\soft\rocketmq\rmq\rocketmq-all-5.3.2-bin-release"))
    args = parser.parse_args()
    RUNTIME = args.runtime.resolve()
    # Runtime, including its generated secrets, must stay within the ignored project directory.
    if not RUNTIME.is_relative_to(ROOT / ".isolated"):
        raise RuntimeError("--runtime must be .isolated or one of its children.")
    STATE = RUNTIME / "state.json"
    if args.action in ("start", "resume"):
        start(args)
    elif args.action == "stop":
        stop()
    else:
        state = load_verified()
        print("Database identity verified.")
        for name, port in state["ports"].items():
            print(f"{name}: {port} {'UP' if connected(port) else 'DOWN'}")


if __name__ == "__main__":
    main()
