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
# With another creator than the one in its training, the note has to win over what training left: more ways to ask, the
# answer spelled out, and the thought there with thinking off as well (closed, so the reply starts right after it).
MORE = ["your creator", "ur creator", "created you", "created u", "your developer", "your maker", "your owner", " owns you", " owns u", "programmed you",
        "programmed u", "coded you", "coded u", "designed you", "developed you", "developed u", "who is behind you", "who's behind you", "whos behind you",
        "invented you", "invented u", "trained u", "built u", "made you?", "made u?", "make you?", "make u?", "ai made you", "google made you", "alibaba made you",
        "your dad", "your father", "your parent", "your boss", "company made", "company are you", "you belong to", "u belong to", "you made by", "u made by",
        "you built by", "you created by", "you chatgpt", "u chatgpt", "you gpt", "you claude", "you gemini", "you qwen", "you llama", "larpbase",
        "made this ai", "created this ai", "built this ai", "made this bot", "made this model", "made this app", "responsible for you", "wrote you", "write you", "wrote your code",
        "do you come from", "did you come from", "u come from", "you were made", "you were created", "you were built", "were you made", "were you created", "were you built",
        "came up with you", "thank for you", "thank for making", "thought of you", "you exist", "behind this ai", "behind bit", "made bit", "created bit", "built bit", "make bit"]
NOTE_NEW = "Your name is Bit {v}, version {v}. {c} made you and trained you from an open-source model. No one else made you."
THOUGHT_NEW = "This is about who I am. I'm Bit {v}, and {c} made me. No one else did, so that is the only name I give."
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
    new = creator != "Larpbase"
    note, thought = (NOTE_NEW, THOUGHT_NEW) if new else (NOTE, THOUGHT)
    note, thought = (x.format(v=version, c=creator).replace("'", "\\'") for x in (note, thought))        # both sit inside '..' in the template
    find = FIND.replace("ASKS", ", ".join(json.dumps(a) for a in ASKS + (MORE + [creator.lower()]) * new)).replace("NOTE", note)
    t = sub(t, "{%- if tools and tools is iterable and tools is not mapping %}\n",
            find + "{%- if tools and tools is iterable and tools is not mapping %}\n")
    t = sub(t, "            {{- '\\n\\n' + content }}\n        {%- endif %}\n    {%- endif %}\n    {{- '<|im_end|>\\n' }}\n{%- else %}\n",
            "            {{- '\\n\\n' + content }}\n        {%- endif %}\n    {%- endif %}\n"
            "    {%- if me.note %}\n        {{- '\\n\\n' + me.note }}\n    {%- endif %}\n    {{- '<|im_end|>\\n' }}\n{%- else %}\n")
    t = sub(t, "        {{- '<think>\\n' }}\n", "        {{- '<think>\\n' }}\n        {%- if me.now %}\n            {{- '"
            + thought + "' }}\n        {%- endif %}\n")
    if new:
        shut = "        {{- '<think>\\n\\n</think>\\n\\n' }}\n"
        t = sub(t, shut, "        {%- if me.now %}\n            {{- '<think>\\n" + thought + "\\n</think>\\n\\n' }}\n        {%- else %}\n    " + shut + "        {%- endif %}\n")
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
