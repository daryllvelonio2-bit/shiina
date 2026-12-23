import glob, xml.etree.ElementTree as ET
for f in sorted(glob.glob('/tmp/opencode/test-reports/**/*.xml', recursive=True)):
    try:
        root = ET.parse(f).getroot()
    except Exception:
        continue
    for tc in root.iter('testcase'):
        for fail in list(tc):
            if fail.tag in ('failure', 'error'):
                print(tc.get('classname'), '>', tc.get('name'))
                print((fail.text or '')[:1200])
                print('---')
