from PIL import Image, ImageDraw
def grad(w,h,mode="RGB"):
    im=Image.new(mode,(w,h))
    px=im.load()
    for y in range(h):
        for x in range(w):
            px[x,y]=((x*255//w),(y*255//h),((x+y)*255//(w+h))) + ((255,) if mode=="RGBA" else ())
    d=ImageDraw.Draw(im)
    d.ellipse((w//4,h//4,3*w//4,3*h//4),outline=(255,255,255),width=max(2,w//50))
    return im
grad(200,150).save("/out/photo-lossy-200x150.webp","WEBP",quality=80)
a=grad(128,128,"RGBA")
px=a.load()
for y in range(128):
    for x in range(64): px[x,y]=px[x,y][:3]+(0,)   # left half fully transparent
a.save("/out/photo-lossless-alpha-128x128.webp","WEBP",lossless=True)
grad(2400,1800).save("/out/photo-large-2400x1800.webp","WEBP",quality=60)
grad(40,40).save("/out/tiny-40x40.webp","WEBP",quality=80)
