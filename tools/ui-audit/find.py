# Prints "x y" for the centre of the first node whose text or content-desc equals argv[2] in the uiautomator dump argv[1].
import re, sys, xml.etree.ElementTree as ET
want = sys.argv[2]
for n in ET.parse(sys.argv[1]).iter('node'):
    if n.get('text') == want or n.get('content-desc') == want:
        a, b, c, d = map(int, re.findall(r'\d+', n.get('bounds')))
        print((a + c) // 2, (b + d) // 2); sys.exit(0)
sys.exit(1)
