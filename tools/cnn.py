import numpy as np
from PIL import Image
W=dict(np.load('/tmp/claude-0/-home-claude/2828fdcc-c953-574f-b00c-0514d3ea67a8/scratchpad/bot/pesos.npz'))
def conv(x,w,b):
    C,H,Wd=x.shape; xp=np.pad(x,((0,0),(1,1),(1,1)))
    cols=np.stack([xp[:,i:i+H,j:j+Wd] for i in range(3) for j in range(3)],1).reshape(C*9,H*Wd)
    return (w.reshape(w.shape[0],-1)@cols + b[:,None]).reshape(-1,H,Wd)
def pool(x): C,H,Wd=x.shape; return x[:,:H//2*2,:Wd//2*2].reshape(C,H//2,2,Wd//2,2).max((2,4))
def fwd(img):
    im=Image.fromarray(img).resize((128,128),Image.BILINEAR)
    x=np.asarray(im,dtype=np.float32)/255.0
    x=((x-np.array([0.485,0.456,0.406]))/np.array([0.229,0.224,0.225])).transpose(2,0,1).astype(np.float32)
    r=lambda a:np.maximum(a,0)
    for k in (1,2,3): x=pool(r(conv(x,W[f'conv{k}.weight'],W[f'conv{k}.bias'])))
    h=r(W['fc1.weight']@x.reshape(-1)+W['fc1.bias']); z=float((W['fc2.weight']@h+W['fc2.bias'])[0])
    return 1/(1+np.exp(-z)), z
