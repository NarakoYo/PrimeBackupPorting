$ErrorActionPreference = 'Stop'
py -3.13 -m unittest discover -s tests -p 'test_*.py' -v

