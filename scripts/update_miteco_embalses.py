#!/usr/bin/env python3
"""
Descarga el histórico oficial de embalses del MITECO (BD-Embalses.zip),
extrae el último Boletín Hidrológico Semanal disponible y genera
docs/embalses.json y app/src/main/assets/web/embalses.json.

Requiere `mdbtools` (mdb-tables y mdb-export) instalado en el sistema.
"""

from __future__ import annotations

import csv
import io
import json
import os
import re
import subprocess
import tempfile
import unicodedata
import urllib.request
import zipfile
from collections import defaultdict
from datetime import datetime
from pathlib import Path

MITECO_ZIP_URL = (
    "https://www.miteco.gob.es/content/dam/miteco/es/agua/temas/"
    "evaluacion-de-los-recursos-hidricos/boletin-hidrologico/"
    "Historico-de-embalses/BD-Embalses.zip"
)

REPO_ROOT = Path(__file__).resolve().parent.parent
MAP_PATH = REPO_ROOT / "scripts" / "reservoir_provinces_map.json"
OUTPUT_PATHS = [
    REPO_ROOT / "docs" / "embalses.json",
    REPO_ROOT / "app" / "src" / "main" / "assets" / "web" / "embalses.json",
]


def normalize(text: str) -> str:
    if not text:
        return ""
    decomposed = unicodedata.normalize("NFD", text)
    stripped = "".join(ch for ch in decomposed if unicodedata.category(ch) != "Mn")
    return re.sub(r"[^a-z0-9]+", " ", stripped.lower()).strip()


def parse_float(raw: str) -> float:
    if not raw:
        return 0.0
    cleaned = raw.strip().replace(",", ".")
    try:
        return float(cleaned)
    except ValueError:
        return 0.0


def parse_date(raw: str) -> datetime | None:
    s = (raw or "").strip()
    if not s:
        return None
    for fmt in (
        "%Y-%m-%d",
        "%Y-%m-%d %H:%M:%S",
        "%m/%d/%y %H:%M:%S",
        "%m/%d/%Y %H:%M:%S",
        "%d/%m/%Y",
        "%m/%d/%Y",
    ):
        try:
            return datetime.strptime(s, fmt)
        except ValueError:
            continue
    return None


def download_miteco_zip(dest_zip: Path) -> None:
    req = urllib.request.Request(
        MITECO_ZIP_URL,
        headers={
            "User-Agent": "MinimalWeatherWidget-MITECO-Updater/1.0 (+https://github.com/j79mgo-sys/MinimalWeatherWidget)"
        },
    )
    with urllib.request.urlopen(req, timeout=120) as resp:
        dest_zip.write_bytes(resp.read())


def find_mdb_table(mdb_path: Path) -> str:
    result = subprocess.run(
        ["mdb-tables", "-1", str(mdb_path)],
        check=True,
        capture_output=True,
        text=True,
    )
    tables = [line.strip() for line in result.stdout.splitlines() if line.strip()]
    for t in tables:
        if "embalse" in t.lower() or "datos" in t.lower():
            return t
    if not tables:
        raise RuntimeError("No se encontraron tablas en BD-Embalses.mdb")
    return tables[0]


def export_latest_rows(mdb_path: Path, table_name: str) -> tuple[datetime, list[dict]]:
    # Usar formato de fecha ISO para evitar ambigüedad de locale
    proc = subprocess.Popen(
        ["mdb-export", "-D", "%Y-%m-%d", str(mdb_path), table_name],
        stdout=subprocess.PIPE,
        stderr=subprocess.PIPE,
        text=True,
        encoding="utf-8",
        errors="replace",
    )
    assert proc.stdout is not None

    reader = csv.DictReader(proc.stdout)
    latest_date: datetime | None = None
    latest_rows: list[dict] = []

    for row in reader:
        dt = parse_date(row.get("FECHA", ""))
        if dt is None:
            continue
        if latest_date is None or dt > latest_date:
            latest_date = dt
            latest_rows = [row]
        elif dt == latest_date:
            latest_rows.append(row)

    stderr_out = proc.stderr.read() if proc.stderr else ""
    ret = proc.wait()
    if ret != 0:
        raise RuntimeError(f"mdb-export falló (código {ret}): {stderr_out}")
    if latest_date is None or not latest_rows:
        raise RuntimeError("No se pudieron leer filas válidas de BD-Embalses.mdb")

    return latest_date, latest_rows


def build_json(latest_date: datetime, rows: list[dict], province_map: dict) -> dict:
    # Índice secundario por nombre normalizado por si cambia el nombre de la cuenca
    by_name_only: dict[str, dict] = {}
    for key, info in province_map.items():
        name_part = key.split("|", 1)[0]
        by_name_only.setdefault(name_part, info)

    by_community: dict[str, dict[str, list[dict]]] = defaultdict(lambda: defaultdict(list))
    nat_stored = 0.0
    nat_capacity = 0.0
    matched_count = 0
    unmatched: list[str] = []

    for row in rows:
        basin = (row.get("AMBITO_NOMBRE") or "").strip()
        raw_name = (row.get("EMBALSE_NOMBRE") or "").strip()
        cap = round(parse_float(row.get("AGUA_TOTAL", "")), 1)
        stored = round(parse_float(row.get("AGUA_ACTUAL", "")), 1)
        if not raw_name or cap <= 0:
            continue

        norm_name = normalize(raw_name)
        norm_basin = normalize(basin)
        info = province_map.get(f"{norm_name}|{norm_basin}") or by_name_only.get(norm_name)

        if not info:
            unmatched.append(f"{raw_name} ({basin})")
            continue

        matched_count += 1
        nat_stored += stored
        nat_capacity += cap

        by_community[info["community"]][info["province"]].append(
            {
                "name": info["displayName"],
                "capacityHm3": cap,
                "storedHm3": stored,
                "basin": basin,
            }
        )

    if unmatched:
        print(f"Aviso: {len(unmatched)} embalses sin mapeo provincial: {', '.join(unmatched[:10])}")

    communities_out = []
    for comm_name in sorted(by_community.keys()):
        provinces_out = []
        for prov_name in sorted(by_community[comm_name].keys()):
            res_list = sorted(
                by_community[comm_name][prov_name],
                key=lambda r: (-r["capacityHm3"], r["name"]),
            )
            p_stored = round(sum(r["storedHm3"] for r in res_list), 1)
            p_cap = round(sum(r["capacityHm3"] for r in res_list), 1)
            p_pct = round((p_stored / p_cap) * 100.0, 1) if p_cap > 0 else 0.0
            provinces_out.append(
                {
                    "provinceName": prov_name,
                    "storedHm3": p_stored,
                    "capacityHm3": p_cap,
                    "percentage": p_pct,
                    "reservoirs": res_list,
                }
            )
        communities_out.append(
            {
                "communityName": comm_name,
                "provinces": provinces_out,
            }
        )

    nat_pct = round((nat_stored / nat_capacity) * 100.0, 1) if nat_capacity > 0 else 0.0

    return {
        "updatedDate": latest_date.strftime("%d/%m/%Y"),
        "updatedDateIso": latest_date.strftime("%Y-%m-%d"),
        "source": "MITECO (Boletín Hidrológico Semanal)",
        "national": {
            "storedHm3": round(nat_stored, 1),
            "capacityHm3": round(nat_capacity, 1),
            "percentage": nat_pct,
            "reservoirCount": matched_count,
        },
        "communities": communities_out,
    }


def main() -> None:
    if not MAP_PATH.exists():
        raise FileNotFoundError(f"No existe el archivo de mapeo: {MAP_PATH}")
    province_map = json.loads(MAP_PATH.read_text(encoding="utf-8"))

    with tempfile.TemporaryDirectory() as tmpdir:
        tmp = Path(tmpdir)
        zip_path = tmp / "BD-Embalses.zip"
        print(f"Descargando {MITECO_ZIP_URL} ...")
        download_miteco_zip(zip_path)

        with zipfile.ZipFile(zip_path, "r") as zf:
            mdb_names = [n for n in zf.namelist() if n.lower().endswith(".mdb")]
            if not mdb_names:
                raise RuntimeError("BD-Embalses.zip no contiene ningún archivo .mdb")
            extracted = Path(zf.extract(mdb_names[0], tmp))

        table_name = find_mdb_table(extracted)
        print(f"Leyendo tabla '{table_name}' ...")
        latest_date, rows = export_latest_rows(extracted, table_name)
        print(
            f"Último boletín MITECO: {latest_date.strftime('%d/%m/%Y')} "
            f"({len(rows)} embalses)"
        )

        payload = build_json(latest_date, rows, province_map)
        formatted = json.dumps(payload, ensure_ascii=False, indent=2) + "\n"

        for out_path in OUTPUT_PATHS:
            out_path.parent.mkdir(parents=True, exist_ok=True)
            out_path.write_text(formatted, encoding="utf-8")
            print(f"Escrito {out_path} ({len(formatted):,} bytes)")

        print(
            f"Total nacional: {payload['national']['storedHm3']} / "
            f"{payload['national']['capacityHm3']} hm³ "
            f"({payload['national']['percentage']}%)"
        )


if __name__ == "__main__":
    main()
