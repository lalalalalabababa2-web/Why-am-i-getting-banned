#!/bin/bash
# One distill round on a rented GPU box (bit_distill_kaggle.py, which reads its round from the work repo).
# Needs HF_TOKEN in the environment. Everything the run makes is uploaded to the work repo as it goes, so stop the
# box (billing) as soon as this exits.
set -x
export WORK=/workspace/work BIG=/workspace/big
mkdir -p "$WORK" "$BIG" /workspace/in
pip install -q transformers==5.26.0 safetensors tokenizers pyarrow huggingface_hub sentencepiece protobuf pillow cmake
python -c "from huggingface_hub import hf_hub_download as d
d('Jaydonpalmer/bit-2b-liquid-work', 'bit4b/distill-in/bit_distill_kaggle.py', local_dir='/workspace/in')"
python /workspace/in/bit4b/distill-in/bit_distill_kaggle.py 2>&1 | tee -a /workspace/run.log
