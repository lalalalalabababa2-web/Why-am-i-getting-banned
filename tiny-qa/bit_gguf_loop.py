"""Copy a Qwen3.5 GGUF with a block of its layers run again: SPEC "a-b xR" runs layers a..b R times in a row.
The repeated layers are written again (stock llama.cpp can't share them); the MTP layer stays last.
    PYTHONPATH=third_party/llama.cpp/gguf-py python3 bit_gguf_loop.py IN.gguf OUT.gguf 16-19x2"""
import re
import sys

import gguf


def order(n_trunk, spec):
    a, b, r = map(int, re.fullmatch(r"(\d+)-(\d+)x(\d+)", spec).groups())
    assert 0 <= a <= b < n_trunk and r >= 1
    return list(range(b + 1)) + list(range(a, b + 1)) * (r - 1) + list(range(b + 1, n_trunk))


def main(src, dst, spec):
    rd = gguf.GGUFReader(src)
    arch = rd.fields["general.architecture"].contents()
    n_all = rd.fields[f"{arch}.block_count"].contents()
    n_mtp = rd.fields[f"{arch}.nextn_predict_layers"].contents() if f"{arch}.nextn_predict_layers" in rd.fields else 0
    trunk = order(n_all - n_mtp, spec)
    new = trunk + list(range(n_all - n_mtp, n_all))          # new layer j runs old layer new[j]
    recr = rd.fields[f"{arch}.attention.recurrent_layers"].contents()
    w = gguf.GGUFWriter(dst, arch=arch, endianess=rd.endianess)
    for f in rd.fields.values():
        if f.name == "general.architecture" or f.name.startswith("GGUF."):
            continue
        vt = f.types[0]
        st = f.types[-1] if vt == gguf.GGUFValueType.ARRAY else None
        val = f.contents()
        if f.name == f"{arch}.block_count":
            val = len(new)
        elif f.name == f"{arch}.attention.recurrent_layers":
            val = [recr[o] for o in new]
        w.add_key_value(f.name, val, vt, sub_type=st)
    w.add_key_value("bit.loop", spec, gguf.GGUFValueType.STRING)
    by_layer, rest = {}, []
    for t in rd.tensors:
        m = re.match(r"blk\.(\d+)\.(.*)", t.name)
        (by_layer.setdefault(int(m.group(1)), []).append((m.group(2), t)) if m else rest.append((t.name, t)))
    out = [(n, t) for n, t in rest] + [(f"blk.{j}.{s}", t) for j, o in enumerate(new) for s, t in by_layer[o]]
    for n, t in out:
        w.add_tensor_info(n, t.data.shape, t.data.dtype, t.data.nbytes, t.tensor_type)
    w.write_header_to_file()
    w.write_kv_data_to_file()
    w.write_ti_data_to_file()
    for n, t in out:
        w.write_tensor_data(t.data, tensor_endianess=rd.endianess)
    w.close()
    print(spec, len(new), "layers ->", dst)


if __name__ == "__main__":
    main(*sys.argv[1:4])
