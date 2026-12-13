"""Generate annotation-only, reproducible ECG-reference windows. No clinical data from ALKE.
PhysioNet AFDB v1.0.0 DOI 10.13026/C2MW2D, MITDB v1.0.0 DOI 10.13026/C2F305.
Attribution: Moody & Mark (1983; 2001), PhysioNet, ODC-By 1.0.
This evaluates the interval classifier, not wearable motion/wear/PPG signal quality.
"""
import argparse
import bisect
import pathlib
import time
import urllib.request
import wfdb

BEATS = set("N L R B A a J S V r F e j n E / f Q ?".split())
ECTOPIC = set("A a J S V r F e j n E".split())

def fetch(dataset, name, target):
    target.parent.mkdir(parents=True, exist_ok=True)
    if target.exists() and target.stat().st_size > 0:
        return
    for attempt in range(4):
        for base in ("https://physionet.org/files/", "https://physionet-open.s3.amazonaws.com/"):
            try:
                with urllib.request.urlopen(base + dataset + "/1.0.0/" + name, timeout=45) as resp:
                    data = resp.read()
                if not data:
                    raise ValueError("empty response")
                target.write_bytes(data)
                return
            except Exception as exc:
                last = exc
        time.sleep(2 ** attempt)
    raise RuntimeError(f"Cannot obtain {dataset}/{name}: {last}")

def prepare(dataset, cache, out):
    fs = 250 if dataset == "afdb" else 360
    records_path = cache / dataset / "RECORDS"
    fetch(dataset, "RECORDS", records_path)
    records = records_path.read_text().split()
    assert len(records) == (25 if dataset == "afdb" else 48), (dataset, len(records))
    total = 0
    for record in records:
        stem = cache / dataset / record
        fetch(dataset, record + ".atr", stem.with_suffix(".atr"))
        atr = wfdb.rdann(str(stem), "atr")
        if dataset == "afdb":
            ext = "qrsc" if record in ("05091","07859") else "qrs"
            fetch(dataset, record + "." + ext, stem.with_suffix("." + ext))
            ann = wfdb.rdann(str(stem), ext)
        else:
            ann = atr
        rhythms = [(int(t), note.strip().lstrip("(").split()[0])
                   for t,note in zip(atr.sample,atr.aux_note)
                   if note and note.strip().startswith("(") and note.strip().lstrip("(").split()]
        rhythm_times = [r[0] for r in rhythms]
        # Unknown rhythm before first annotation must not become a negative case.
        beats = [(int(t), symbol) for t,symbol in zip(ann.sample,ann.symbol) if symbol in BEATS]
        if not beats:
            raise ValueError(f"No beats in {dataset}/{record}")
        ts = [t for t,_ in beats]
        width = fs * 300
        end = (ts[-1] // width) * width
        for start in range(0,end,width):
            stop = start + width
            r = bisect.bisect_right(rhythm_times,start)-1
            changes = bisect.bisect_left(rhythm_times,stop)
            labels = [label == "AFIB" for _,label in rhythms[max(r,0):changes]]
            label = "UNKNOWN" if r < 0 or not labels else (
                "AF" if all(labels) else ("NON_AF" if not any(labels) else "MIXED"))
            lo = bisect.bisect_left(ts,start)
            hi = bisect.bisect_left(ts,stop)
            selected = beats[lo:hi]
            eligible = len(selected)>=129 and selected[0][0]-start <= 5*fs and stop-selected[-1][0] <= 6*fs
            intervals = [round((b[0]-a[0])*1000/fs) for a,b in zip(selected,selected[1:])] if eligible else []
            # No interpolation of missed beats or removal of outliers before classifier.
            ectopy = sum(symbol in ECTOPIC for _,symbol in selected) if dataset=="mitdb" else -1
            if not intervals or any(v<250 or v>2200 for v in intervals):
                intervals = []
            out.write("\t".join([dataset,record,str(start//fs),label,str(ectopy),
                      ",".join(map(str,intervals)) or "-"])+"\n")
            total += 1
        print(f"{dataset}/{record}: {len(beats)} annotated beats", flush=True)
    print(f"{dataset}: {total} five-minute windows", flush=True)

if __name__ == "__main__":
    p = argparse.ArgumentParser()
    p.add_argument("--output",required=True,type=pathlib.Path)
    p.add_argument("--cache",required=True,type=pathlib.Path)
    args = p.parse_args()
    args.output.parent.mkdir(parents=True,exist_ok=True)
    with args.output.open("w") as out:
        out.write("dataset\trecord\tstart_sec\tlabel\tectopic_beats\trr_ms\n")
        for dataset in ("afdb","mitdb"):
            prepare(dataset,args.cache,out)
