import json


def unique_object(pairs):
    obj = {}
    for key, value in pairs:
        if key in obj:
            raise ValueError('duplicate JSON key: ' + key)
        obj[key] = value
    return obj


def read_evidence(path):
    return json.loads(path.read_text(encoding='utf-8'), object_pairs_hook=unique_object)
