#!/usr/bin/env python3
"""Teach a Bit model file its own version number, without training.

The number goes into the chat template, which both phone formats carry (GGUF and MNN take it from
the Hugging Face folder). The template adds one line to the system message and starts the thought, and only in a chat
where someone asks the model who it is, in a short message: every other chat reads exactly as it did before, so the
model's scores stay what they were.

  python3 -I bit_name.py HF_DIR 1228 ["Creator Name"]      (before the GGUF conversion and the MNN export)
"""
import json
import os
import sys

ASKS = ["your name", "ur name", "who are you", "who r u", "who are u", "what are you", "are you bit", "are u bit", "r u bit",
        "you are bit", "you're bit", "hi bit", "hey bit", "hello bit", "your version", "ur version", "your number",
        "version are you", "version are u", "version of bit", "version of you", "model are you", "model are u", "model is this",
        "bit are you", "bit are u", "ai are you", "ai are u", "who made you", "who made u", "who created you", "who built you",
        "who trained you", "about yourself", "introduce yourself", "call you", "bit 12", "bit 4b", "bit4b"]
NOTE = ("Your name is Bit {v}. Your old name was Bit 4B; do not use it. In your thoughts and your answers, "
        "you are Bit {v}, version {v}, made by {c}.")
THOUGHT = "This is about who I am: Bit {v}, made by {c}."      # training left "I'm Bit 4B" in its thoughts: the note alone fails 1 in 10
FIND = """{%- set me = namespace(note='', now=false) %}
{%- for m in messages %}
    {%- if m.role == 'user' %}
        {%- set me.now = false %}
    {%- endif %}
    {%- if m.role == 'user' and m.content is string and m.content|length < 160 %}
        {%- set low = m.content|lower %}
        {%- for ask in [ASKS] %}
            {%- if ask in low %}
                {%- set me.note = 'NOTE' %}
                {%- set me.now = true %}
            {%- endif %}
        {%- endfor %}
    {%- endif %}
{%- endfor %}
"""
MARK = "{%- set me = namespace(note="


def named(t, version, creator="Larpbase"):
    """The template [t] with the version and who made it."""
    def sub(t, a, b):
        assert t.count(a) == 1, f"{t.count(a)} places in the template read {a!r}"
        return t.replace(a, b)
    assert MARK not in t, "this template already carries a version"
    assert str(version).isalnum(), version
    assert creator and all(x.isalnum() or x in " .-" for x in creator), creator       # it goes inside quotes in the template
    find = FIND.replace("ASKS", ", ".join(json.dumps(a) for a in ASKS)).replace("NOTE", NOTE.format(v=version, c=creator))
    t = sub(t, "{%- if tools and tools is iterable and tools is not mapping %}\n",
            find + "{%- if tools and tools is iterable and tools is not mapping %}\n")
    t = sub(t, "            {{- '\\n\\n' + content }}\n        {%- endif %}\n    {%- endif %}\n    {{- '<|im_end|>\\n' }}\n{%- else %}\n",
            "            {{- '\\n\\n' + content }}\n        {%- endif %}\n    {%- endif %}\n"
            "    {%- if me.note %}\n        {{- '\\n\\n' + me.note }}\n    {%- endif %}\n    {{- '<|im_end|>\\n' }}\n{%- else %}\n")
    t = sub(t, "        {{- '<think>\\n' }}\n", "        {{- '<think>\\n' }}\n        {%- if me.now %}\n            {{- '"
            + THOUGHT.format(v=version, c=creator) + "' }}\n        {%- endif %}\n")
    return sub(t, "        {{- '<|im_start|>system\\n' + content + '<|im_end|>\\n' }}\n    {%- endif %}\n",
               "        {%- if me.note %}\n            {%- set content = content + '\\n\\n' + me.note %}\n        {%- endif %}\n"
               "        {{- '<|im_start|>system\\n' + content + '<|im_end|>\\n' }}\n"
               "    {%- elif me.note %}\n        {{- '<|im_start|>system\\n' + me.note + '<|im_end|>\\n' }}\n    {%- endif %}\n")


if __name__ == "__main__":
    folder, version, *creator = sys.argv[1:]
    p, q = os.path.join(folder, "chat_template.jinja"), os.path.join(folder, "tokenizer_config.json")
    t = named(open(p, encoding="utf-8").read(), version, *creator)
    open(p, "w", encoding="utf-8").write(t)
    c = json.load(open(q, encoding="utf-8"))
    if "chat_template" in c:
        c["chat_template"] = t
        json.dump(c, open(q, "w", encoding="utf-8"), ensure_ascii=False, indent=2)
    print(f"the template now says Bit {version}: {len(t)} characters")
