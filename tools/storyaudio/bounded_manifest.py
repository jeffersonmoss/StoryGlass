"""Versioned request bounds augment measured cues; they never become word cues."""
from bisect import bisect_right
import re

SCHEMA = 'storyglass-audiobook-bounded-v3'
TIMING_SCHEMA = 'storyglass-generator-timing-v1'
MAX_SPANS = 100_000
MAX_SPAN_MS = 300_000
MAX_CUE_SPILL_MS = 2_000
HEX = re.compile(r'[0-9a-f]{64}')


def integer(value):
    return type(value) is int


def _validate_generation_cues(cues, by_track, rate):
    """Allow small conflicts with a single proven owner, keeping the raw cues."""
    for index, track_cues in cues.items():
        spans = by_track.get(index, [])
        position = owner = 0
        usable = False
        for _, start, end, first, last, *_ in track_cues:
            start_frame, end_frame = start * rate, end * rate
            while position < len(spans) and spans[position][2] * 1_000 <= start_frame:
                position += 1
            conflict = position > 0 and first < spans[position - 1][4]
            following = position
            while following < len(spans) and spans[following][1] * 1_000 < end_frame:
                span = spans[following]
                conflict |= not span[3] <= first < last <= span[4]
                following += 1
            conflict |= following < len(spans) and last > spans[following][3]
            if not conflict:
                usable = True
                continue
            while owner < len(spans) and spans[owner][4] <= first:
                owner += 1
            if owner == len(spans) or not spans[owner][3] <= first < last <= spans[owner][4]:
                raise ValueError('Conflicting measured cue has no single generation owner')
            span = spans[owner]
            if max(span[1] * 1_000 - start_frame, end_frame - span[2] * 1_000) > MAX_CUE_SPILL_MS * rate:
                raise ValueError('Conflicting measured cue exceeds generation tolerance')
            yield index, start
        if not usable:
            raise ValueError('Every track requires usable measured navigation cues')


def validate(manifest, *, source_sha256=None, suppressed_cues=None):
    """Validate v3's strict envelope and structural/measurement separation.

    Audio member hashing remains the enclosing archive validator's job.
    """
    required = {'schema', 'editionId', 'canonicalSha256', 'canonicalLength',
                'tracks', 'cues', 'generationTiming'}
    if (not isinstance(manifest, dict) or manifest.get('schema') != SCHEMA or
            not required <= manifest.keys() <= required | {'timingGaps'}):
        raise ValueError('Invalid bounded timing schema or fields')
    if (any(not isinstance(manifest[k], str) or not HEX.fullmatch(manifest[k])
            for k in ('editionId', 'canonicalSha256')) or
            not integer(manifest['canonicalLength']) or not 0 < manifest['canonicalLength'] <= 2_147_483_647):
        raise ValueError('Invalid canonical identity')
    timing = manifest['generationTiming']
    if (not isinstance(timing, dict) or set(timing) != {'schema', 'sourceSha256',
            'bindingSha256', 'handoffSha256', 'sampleRate', 'spans'} or
            timing['schema'] != TIMING_SCHEMA or
            any(not isinstance(timing[k], str) or not HEX.fullmatch(timing[k])
                for k in ('sourceSha256', 'bindingSha256', 'handoffSha256')) or
            source_sha256 is not None and timing['sourceSha256'] != source_sha256):
        raise ValueError('Generation provenance/source identity mismatch')
    rate, spans = timing['sampleRate'], timing['spans']
    if (not integer(rate) or not 8_000 <= rate <= 192_000 or
            not isinstance(spans, list) or not 1 <= len(spans) <= MAX_SPANS):
        raise ValueError('Invalid generation clock or span count')
    tracks, cues = manifest['tracks'], manifest['cues']
    if (not isinstance(tracks, list) or not 1 <= len(tracks) <= 2_000 or
            not isinstance(cues, list) or not 1 <= len(cues) <= 500_000):
        raise ValueError('Tracks and measured cues required')
    previous_track = previous_end = previous_text = -1
    track_keys = {'trackId', 'relativePath', 'mediaType', 'sha256', 'byteLength',
                  'durationMs', 'canonicalStart', 'canonicalEndExclusive'}
    ids, paths = set(), set()
    total_bytes = total_ms = 0
    for track in tracks:
        if not isinstance(track, dict) or set(track) != track_keys:
            raise ValueError('Invalid strict track fields')
        name = track['relativePath']
        if (not isinstance(track['trackId'], str) or
                not re.fullmatch(r'[A-Za-z0-9][A-Za-z0-9._-]{0,63}', track['trackId']) or
                track['trackId'] in ids or
                not isinstance(name, str) or not 7 <= len(name.encode('utf-16-le')) // 2 <= 240 or
                not name.startswith('audio/') or '\\' in name or
                any(p in {'', '.', '..'} for p in name.split('/')) or name in paths or
                not isinstance(track['mediaType'], str) or
                not re.fullmatch(r'audio/[a-z0-9][a-z0-9.+-]{0,63}', track['mediaType']) or
                not isinstance(track['sha256'], str) or not HEX.fullmatch(track['sha256']) or
                any(not integer(track[k]) for k in ('byteLength', 'durationMs', 'canonicalStart', 'canonicalEndExclusive')) or
                not 0 < track['byteLength'] <= 4 * 1024 ** 3 or
                not 0 < track['durationMs'] <= 14 * 24 * 3600_000 or
                not max(0, previous_text) <= track['canonicalStart'] < track['canonicalEndExclusive'] <= manifest['canonicalLength']):
            raise ValueError('Invalid track identity, extent, size or order')
        previous_text = track['canonicalEndExclusive']
        ids.add(track['trackId']); paths.add(name)
        total_bytes += track['byteLength']; total_ms += track['durationMs']
    if total_bytes > 64 * 1024 ** 3 or total_ms > 30 * 24 * 3600_000:
        raise ValueError('Total audiobook size/duration exceeds limit')
    by_track = {}
    previous_track = previous_end = previous_text = -1
    for span in spans:
        if not isinstance(span, list) or len(span) != 5 or not all(map(integer, span)):
            raise ValueError('Generation spans require five integers')
        index, start, end, first, last = span
        if not 0 <= index < len(tracks):
            raise ValueError('Unknown generation track')
        track = tracks[index]
        if (not previous_track <= index or not 0 <= start < end or
                end * 1_000 > (track['durationMs'] + 1) * rate or
                (end - start) * 1_000 > MAX_SPAN_MS * rate or
                index == previous_track and previous_end > start or
                not max(track['canonicalStart'], previous_text) <= first < last <= track['canonicalEndExclusive']):
            raise ValueError('Generation span order, range or duration invalid')
        by_track.setdefault(index, []).append(span)
        previous_track, previous_end, previous_text = index, end, last
    previous_track = previous_end = previous_text = -1
    cues_by_track = {}
    for cue in cues:
        if not isinstance(cue, list) or len(cue) != 9 or not all(map(integer, cue)):
            raise ValueError('Measured word cues require nine integers')
        index, start, end, first, last, chapter, sentence, sentence_end, score = cue
        if not 0 <= index < len(tracks):
            raise ValueError('Unknown cue track')
        track = tracks[index]
        if (not previous_track <= index or not 0 <= start < end <= track['durationMs'] or
                index == previous_track and previous_end > start or
                not max(track['canonicalStart'], previous_text) <= first < last <= track['canonicalEndExclusive'] or
                not 0 <= chapter <= sentence <= first < last <= sentence_end <= manifest['canonicalLength'] or
                not 250 <= score <= 1_000):
            raise ValueError('Measured cue order, range or score invalid')
        previous_track, previous_end, previous_text = index, end, last
        cues_by_track.setdefault(index, []).append(cue)
    if len(cues_by_track) != len(tracks):
        raise ValueError('Every track requires measured navigation cues')
    suppressed = list(_validate_generation_cues(cues_by_track, by_track, rate))
    gaps = manifest.get('timingGaps', [])
    if not isinstance(gaps, list) or len(gaps) > 500_000:
        raise ValueError('Invalid explicit timing gaps')
    previous = {}
    starts = {k: [q[1] for q in values] for k, values in cues_by_track.items()}
    for gap in gaps:
        if (not isinstance(gap, list) or len(gap) != 5 or not all(map(integer, gap)) or
                not 0 <= gap[0] < len(tracks)):
            raise ValueError('Invalid timing gap shape')
        index, start, end, first, last = gap
        track = tracks[index]
        prior = previous.get(index)
        if (not 0 <= start < end <= track['durationMs'] or
                not track['canonicalStart'] <= first <= last <= track['canonicalEndExclusive'] or
                prior is not None and (start < prior[2] or first < prior[4])):
            raise ValueError('Invalid timing gap order/range')
        values = cues_by_track[index]
        i = bisect_right(starts[index], start)
        before = values[i - 1] if i else None
        after = values[i] if i < len(values) else None
        if (start != 0 and (before is None or before[2] != start) or
                end != track['durationMs'] and (after is None or after[1] != end) or
                first != track['canonicalStart'] and (before is None or before[4] != first) or
                last != track['canonicalEndExclusive'] and (after is None or after[3] != last) or
                before is not None and before[2] > start or
                after is not None and after[1] < end):
            raise ValueError('Explicit gap is not bounded by measured cues/track extents')
        previous[index] = gap
    if suppressed_cues is not None:
        suppressed_cues.extend(suppressed)
    return manifest
