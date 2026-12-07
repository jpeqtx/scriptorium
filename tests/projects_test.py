#!/usr/bin/env python3
"""Reference battery for project （作品） management
(ProjectStore.kt mirrors this): the projects.json index
round-trips, and the ordering operations behave.

A project binds existing manuscripts in order (chapters)
and carries materials （資料） of its own. Manuscripts are
referenced, never moved or copied.
"""
import json
import sys


def to_json(data):
    return {
        'projects': [
            {
                'id': p['id'], 'title': p['title'], 'memo': p['memo'],
                'items': [{'key': i['key'], 'name': i['name'],
                           'heading': i.get('heading', ''),
                           'synopsis': i.get('synopsis', ''),
                           'status': i.get('status', '')}
                          for i in p['items']],
                'characters': [{'id': c['id'], 'name': c['name'],
                                'gender': c.get('gender', ''),
                                'background': c.get('background', ''),
                                'personality': c.get('personality', ''),
                                'memo': c.get('memo', '')}
                               for c in p.get('characters', [])],
                'targetChars': p.get('targetChars', 0),
                'materials': [{'id': m['id'], 'title': m['title'],
                               'body': m['body']}
                              for m in p['materials']],
            } for p in data['projects']
        ]
    }


def from_json(root):
    projects = []
    for o in root.get('projects', []):
        projects.append({
            'id': o.get('id', ''), 'title': o.get('title', ''),
            'memo': o.get('memo', ''),
            'items': [{'key': i.get('key', ''), 'name': i.get('name', ''),
                       'heading': i.get('heading', ''),
                       'synopsis': i.get('synopsis', ''),
                       'status': i.get('status', '')}
                      for i in o.get('items', [])],
            'characters': [{'id': c.get('id', ''), 'name': c.get('name', ''),
                            'gender': c.get('gender', ''),
                            'background': c.get('background', ''),
                            'personality': c.get('personality', ''),
                            'memo': c.get('memo', '')}
                           for c in o.get('characters', [])],
            'targetChars': o.get('targetChars', 0),
            'materials': [{'id': m.get('id', ''),
                           'title': m.get('title', ''),
                           'body': m.get('body', '')}
                          for m in o.get('materials', [])],
        })
    return {'projects': projects}


def merge_projects(data, imported):
    """Item 204 (ProjectStore.merge mirrors this): append
    the imported projects whose id the device does not
    already hold; skip the rest. An import never replaces
    or duplicates an existing project.
    Returns (added, skipped)."""
    known = {p['id'] for p in data['projects']}
    added = 0
    skipped = 0
    for p in imported['projects']:
        if p['id'] in known:
            skipped += 1
            continue
        data['projects'].append(p)
        known.add(p['id'])
        added += 1
    return added, skipped


def add_item(project, key, name):
    if any(i['key'] == key for i in project['items']):
        return False
    project['items'].append({'key': key, 'name': name, 'heading': '',
                             'synopsis': '', 'status': ''})
    return True


def move_item(project, index, delta):
    j = index + delta
    if index < 0 or index >= len(project['items']):
        return False
    if j < 0 or j >= len(project['items']):
        return False
    items = project['items']
    items[index], items[j] = items[j], items[index]
    return True


def run():
    fails = 0
    data = {'projects': [{
        'id': 'abc12345', 'title': '長編「港」', 'memo': '全12章の予定',
        'items': [{'key': '第一章.txt', 'name': '第一章.txt',
                   'heading': '港・朝', 'synopsis': '主人公が港に着く',
                   'status': '執筆中'},
                  {'key': 'content://x/2', 'name': '第二章.txt',
                   'heading': '', 'synopsis': '', 'status': ''}],
        'characters': [{'id': 'c1', 'name': '灯台守', 'gender': '男',
                        'background': '元船乗り', 'personality': '寡黙',
                        'memo': ''}],
        'targetChars': 50000,
        'materials': [{'id': 'm1', 'title': '年表',
                       'body': '1901年 港が開ける\n1905年 灯台'}],
    }]}
    back = from_json(json.loads(json.dumps(to_json(data), ensure_ascii=False)))
    if back != data:
        fails += 1
        print('FAIL roundtrip', back)
    p = back['projects'][0]
    if add_item(p, '第一章.txt', '第一章.txt'):
        fails += 1
        print('FAIL dedupe')
    if not add_item(p, '第三章.txt', '第三章.txt'):
        fails += 1
        print('FAIL add')
    if not move_item(p, 2, -1):
        fails += 1
        print('FAIL move')
    if [i['key'] for i in p['items']] != ['第一章.txt', '第三章.txt', 'content://x/2']:
        fails += 1
        print('FAIL order', [i['key'] for i in p['items']])
    if move_item(p, 0, -1) or move_item(p, 2, 1) or move_item(p, 9, 1):
        fails += 1
        print('FAIL move bounds')
    empty = from_json({})
    if empty != {'projects': []}:
        fails += 1
        print('FAIL empty', empty)
    # Item 155: the project a manuscript belongs to, by key
    # (ProjectStore.projectIdOf mirrors this scan).
    def project_id_of(data, key):
        for pr in data['projects']:
            if any(i['key'] == key for i in pr['items']):
                return pr['id']
        return None
    if project_id_of(back, '第三章.txt') != p['id']:
        fails += 1
        print('FAIL projectIdOf file')
    if project_id_of(back, 'content://x/2') != p['id']:
        fails += 1
        print('FAIL projectIdOf uri')
    if project_id_of(back, '無い.txt') is not None:
        fails += 1
        print('FAIL projectIdOf missing')
    # Item 204: merge import — two single-project indexes
    # become two projects; re-importing the same file adds
    # nothing; nothing already held is ever replaced.
    mine = {'projects': [{'id': 'mine0001', 'title': '自分の作品',
                          'memo': '', 'items': [], 'characters': [],
                          'targetChars': 0, 'materials': []}]}
    pkg = {'projects': [{'id': 'pkg00001', 'title': '設定集の作品',
                         'memo': '包み',
                         'items': [{'key': '01-素材台帳.md',
                                    'name': '01-素材台帳.md',
                                    'heading': '', 'synopsis': '',
                                    'status': ''}],
                         'characters': [{'id': 'c9', 'name': '人物9',
                                         'gender': '', 'background': '',
                                         'personality': '', 'memo': ''}],
                         'targetChars': 250000,
                         'materials': [{'id': 'm9', 'title': '資料9',
                                        'body': '本文'}]}]}
    added, skipped = merge_projects(mine, pkg)
    if (added, skipped) != (1, 0) or len(mine['projects']) != 2:
        fails += 1
        print('FAIL merge adds', added, skipped)
    if [p['id'] for p in mine['projects']] != ['mine0001', 'pkg00001']:
        fails += 1
        print('FAIL merge order', [p['id'] for p in mine['projects']])
    got = mine['projects'][1]
    if (got['items'][0]['key'] != '01-素材台帳.md'
            or got['characters'][0]['name'] != '人物9'
            or got['materials'][0]['title'] != '資料9'
            or got['targetChars'] != 250000):
        fails += 1
        print('FAIL merge content', got)
    added, skipped = merge_projects(mine, pkg)
    if (added, skipped) != (0, 1) or len(mine['projects']) != 2:
        fails += 1
        print('FAIL merge reimport', added, skipped)
    if mine['projects'][0]['title'] != '自分の作品':
        fails += 1
        print('FAIL merge kept existing')
    back2 = from_json(json.loads(json.dumps(to_json(mine), ensure_ascii=False)))
    if back2 != mine:
        fails += 1
        print('FAIL merge roundtrip', back2)
    print('fails:', fails)
    return 1 if fails else 0


if __name__ == '__main__':
    sys.exit(run())
