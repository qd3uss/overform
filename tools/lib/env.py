import os
def env(name):
    """A setting from the environment or from tools/.env, an empty string if there is none."""
    if name in os.environ: return os.environ[name]
    try: lines=open(os.path.join(os.path.dirname(os.path.abspath(__file__)),'../.env')).read().splitlines()
    except FileNotFoundError: return ''
    return dict(l.split('=',1) for l in lines if '=' in l and l[0]!='#').get(name,'').strip()
