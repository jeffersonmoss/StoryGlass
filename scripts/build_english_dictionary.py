"""Compile Princeton WordNet 3.0 into the reader's seekable SGD1 format.

Download https://raw.githubusercontent.com/nltk/nltk_data/gh-pages/packages/corpora/wordnet.zip
and pass the zip and a destination resource directory. No runtime network or
Python package dependencies. Ship the notice beside every copy of the index.
"""
from collections import defaultdict
from hashlib import sha256
from pathlib import Path
import argparse
import re
import struct
import zlib
from zipfile import ZipFile

SOURCE = "cbda5ea6eef7f36a97a43d4a75f85e07fccbb4f23657d27b4ccbc93e2646ab59"
BUCKETS = 4096


def inflections(base, part):
    # WordNet supplies irregular exceptions. Regular aliases never displace
    # literal entries (e.g. "saw" is a noun as well as a form of "see").
    if len(base) < 2 or not base.isalpha() or part == "adv":
        return
    consonant_y = base.endswith("y") and base[-2] not in "aeiou"
    if part in ("noun", "verb"):
        if part == "noun" and (base == "man" or base.endswith("woman")):
            yield base[:-3] + "men"
        elif consonant_y:
            yield base[:-1] + "ies"
        elif base.endswith(("s", "x", "ch", "sh", "z")):
            yield base + "es"
        else:
            yield base + "s"
    if part == "verb":
        yield base[:-1]+"ied" if consonant_y else base+("d" if base.endswith("e") else "ed")
        if base.endswith("ie"):
            yield base[:-2]+"ying"
        elif base.endswith("e") and not base.endswith(("ee", "ye", "oe")):
            yield base[:-1]+"ing"
        else:
            yield base+"ing"
    if part == "adj" and len(base) <= 8:
        stem = base[:-1]+"i" if consonant_y else base.removesuffix("e")
        yield stem+"er"
        yield stem+"est"


def wordnet(source):
    entries, aliases = defaultdict(list), defaultdict(set)
    for part, label in (("noun","n."), ("verb","v."), ("adj","adj."), ("adv","adv.")):
        with source.open("wordnet/data."+part) as lines:
            gloss = {row[:8]:row.split(b"|", 1)[1].strip().decode("utf-8")
                     for row in lines if row[:1].isdigit()}
        with source.open("wordnet/index."+part) as lines:
            for row in lines:
                if row.startswith(b" "):
                    continue
                fields = row.split()
                head = fields[0].decode("utf-8").replace("_"," ")
                senses = [gloss[offset] for offset in fields[-int(fields[2]):]]
                entries[head].extend(f"{label} {sense}" for sense in dict.fromkeys(senses))
                for alias in inflections(head, part):
                    aliases[alias].add(head)
        with source.open("wordnet/"+part+".exc") as lines:
            for row in lines:
                word, *roots = row.decode().split()
                aliases[word.replace("_"," ")].update(r.replace("_"," ") for r in roots)
    for key, roots in aliases.items():
        aliases[key] = {root for root in roots if root in entries}
    return entries, aliases


def compile_asset(entries, aliases):
    output = bytearray(b"SGD1" + bytes((BUCKETS + 1) * 4))
    locations, block, pending = {}, bytearray(), []

    def commit():
        compressed = zlib.compress(block, 7)
        if max(len(block),len(compressed)) > 65536:
            raise ValueError("Definition block is too large for the reader")
        for word, start, size in pending:
            locations[word] = f"{len(output)},{len(compressed)},{start},{size}"
        output.extend(compressed)
        block.clear()
        pending.clear()

    for word, senses in sorted(entries.items()):
        body = "\n".join(re.sub(r"\s+"," ",s) for s in senses)
        record = (word+"\t\t"+body).encode()
        if len(block)+len(record)>24576 and pending:
            commit()
        pending.append((word,len(block),len(record)))
        block.extend(record)
    commit()
    buckets = [bytearray() for _ in range(BUCKETS)]
    for key in sorted(entries.keys() | aliases.keys()):
        targets = ([key] if key in entries else []) + sorted(aliases.get(key,set()) - {key})
        if not targets:
            continue
        if len(targets)>24:
            raise ValueError("Too many homonyms")
        line = key+"\t"+";".join(locations[t] for t in targets)+"\n"
        buckets[zlib.crc32(key.encode()) % BUCKETS].extend(line.encode())
    for i, bucket in enumerate(buckets):
        if len(bucket) > 65536:
            raise ValueError("Index bucket is too large")
        struct.pack_into(">I",output,4+4*i,len(output))
        output.extend(zlib.compress(bucket))
    struct.pack_into(">I",output,4+4*BUCKETS,len(output))
    return output


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("zip",type=Path)
    parser.add_argument("resources",type=Path)
    args = parser.parse_args()
    if sha256(args.zip.read_bytes()).hexdigest()!=SOURCE:
        parser.error("Expected the pinned WordNet 3.0 distribution")
    with ZipFile(args.zip) as source:
        entries, aliases = wordnet(source)
        license_data = source.read("wordnet/LICENSE")
    asset = compile_asset(entries, aliases)
    args.resources.mkdir(exist_ok=True,parents=True)
    (args.resources/"English dictionary license.txt").write_bytes(license_data)
    (args.resources/"english.sgd").write_bytes(asset)
    print(f"{len(entries):,} headwords and phrases, {len(asset):,} bytes, SHA-256 {sha256(asset).hexdigest()}")


if __name__ == "__main__":
    main()
