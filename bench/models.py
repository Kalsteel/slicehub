#!/usr/bin/env python3
"""Writes a set of small test models (ASCII STL) that look like classroom prints.

Pure Python, no dependencies. Every model fits the Geeetech M1 Mini (105 x 105 x 95 mm).
Usage: python3 models.py <out_dir>
"""
import math
import os
import sys


def facet(f, a, b, c):
    ux, uy, uz = b[0] - a[0], b[1] - a[1], b[2] - a[2]
    vx, vy, vz = c[0] - a[0], c[1] - a[1], c[2] - a[2]
    nx, ny, nz = uy * vz - uz * vy, uz * vx - ux * vz, ux * vy - uy * vx
    n = math.sqrt(nx * nx + ny * ny + nz * nz) or 1.0
    f.write(f"facet normal {nx/n:.6f} {ny/n:.6f} {nz/n:.6f}\n outer loop\n")
    for p in (a, b, c):
        f.write(f"  vertex {p[0]:.4f} {p[1]:.4f} {p[2]:.4f}\n")
    f.write(" endloop\nendfacet\n")


def area2(poly):
    return sum(poly[i][0] * poly[(i + 1) % len(poly)][1] - poly[(i + 1) % len(poly)][0] * poly[i][1] for i in range(len(poly)))


def triangulate(poly):
    """Ear clipping for a simple counter-clockwise polygon."""
    pts = list(range(len(poly)))
    tris = []

    def inside(p, a, b, c):
        def s(p1, p2, p3):
            return (p1[0] - p3[0]) * (p2[1] - p3[1]) - (p2[0] - p3[0]) * (p1[1] - p3[1])
        d1, d2, d3 = s(p, a, b), s(p, b, c), s(p, c, a)
        return not ((d1 < 0 or d2 < 0 or d3 < 0) and (d1 > 0 or d2 > 0 or d3 > 0))

    guard = 0
    while len(pts) > 3 and guard < 10000:
        guard += 1
        for i in range(len(pts)):
            ia, ib, ic = pts[i - 1], pts[i], pts[(i + 1) % len(pts)]
            a, b, c = poly[ia], poly[ib], poly[ic]
            if (b[0] - a[0]) * (c[1] - a[1]) - (b[1] - a[1]) * (c[0] - a[0]) <= 0:
                continue
            if any(inside(poly[j], a, b, c) for j in pts if j not in (ia, ib, ic)):
                continue
            tris.append((ia, ib, ic))
            pts.pop(i)
            break
    tris.append(tuple(pts))
    return tris


def prism(path, poly, h, z0=0.0):
    if area2(poly) < 0:
        poly = poly[::-1]
    tris = triangulate(poly)
    with open(path, "a") as f:
        for a, b, c in tris:
            facet(f, (*poly[a], z0), (*poly[c], z0), (*poly[b], z0))
            facet(f, (*poly[a], z0 + h), (*poly[b], z0 + h), (*poly[c], z0 + h))
        n = len(poly)
        for i in range(n):
            p, q = poly[i], poly[(i + 1) % n]
            facet(f, (*p, z0), (*q, z0), (*q, z0 + h))
            facet(f, (*p, z0), (*q, z0 + h), (*p, z0 + h))


def circle(r, n=64, cx=0.0, cy=0.0):
    return [(cx + r * math.cos(2 * math.pi * i / n), cy + r * math.sin(2 * math.pi * i / n)) for i in range(n)]


def rounded_rect(w, h, r, n=10):
    pts = []
    for cx, cy, a0 in ((w / 2 - r, h / 2 - r, 0), (-w / 2 + r, h / 2 - r, 90), (-w / 2 + r, -h / 2 + r, 180), (w / 2 - r, -h / 2 + r, 270)):
        for i in range(n + 1):
            a = math.radians(a0 + 90 * i / n)
            pts.append((cx + r * math.cos(a), cy + r * math.sin(a)))
    return pts


def star(ro, ri, k=5):
    return [((ro if i % 2 == 0 else ri) * math.cos(math.pi / 2 + math.pi * i / k),
             (ro if i % 2 == 0 else ri) * math.sin(math.pi / 2 + math.pi * i / k)) for i in range(2 * k)]


def solid_of_revolution(path, profile, n=64):
    """profile: list of (r, z) from bottom (r may be 0 at the ends)."""
    with open(path, "a") as f:
        for i in range(n):
            a0, a1 = 2 * math.pi * i / n, 2 * math.pi * (i + 1) / n
            for (r0, z0), (r1, z1) in zip(profile, profile[1:]):
                p00 = (r0 * math.cos(a0), r0 * math.sin(a0), z0)
                p01 = (r0 * math.cos(a1), r0 * math.sin(a1), z0)
                p10 = (r1 * math.cos(a0), r1 * math.sin(a0), z1)
                p11 = (r1 * math.cos(a1), r1 * math.sin(a1), z1)
                if r0 > 0:
                    facet(f, p00, p01, p11)
                if r1 > 0:
                    facet(f, p00, p11, p10)
        # caps
        r0, z0 = profile[0]
        r1, z1 = profile[-1]
        for i in range(n):
            a0, a1 = 2 * math.pi * i / n, 2 * math.pi * (i + 1) / n
            if r0 > 0:
                facet(f, (0, 0, z0), (r0 * math.cos(a1), r0 * math.sin(a1), z0), (r0 * math.cos(a0), r0 * math.sin(a0), z0))
            if r1 > 0:
                facet(f, (0, 0, z1), (r1 * math.cos(a0), r1 * math.sin(a0), z1), (r1 * math.cos(a1), r1 * math.sin(a1), z1))


def sphere_profile(r, z0=0.0, n=24):
    return [(r * math.sin(math.pi * i / n), z0 + r - r * math.cos(math.pi * i / n)) for i in range(n + 1)]


MODELS = {}


def model(name):
    def wrap(fn):
        MODELS[name] = fn
        return fn
    return wrap


@model("coin_30x3")
def _(p): prism(p, circle(15), 3)

@model("name_tag_50x18x3")
def _(p): prism(p, rounded_rect(50, 18, 4), 3)

@model("star_charm_35x4")
def _(p): prism(p, star(17.5, 7.5), 4)

@model("shield_logo_45x35x4")
def _(p): prism(p, [(-22.5, 12), (-12, 17.5), (12, 17.5), (22.5, 12), (0, -17.5)], 4)

@model("cube_20")
def _(p): prism(p, [(-10, -10), (10, -10), (10, 10), (-10, 10)], 20)

@model("cube_30")
def _(p): prism(p, [(-15, -15), (15, -15), (15, 15), (-15, 15)], 30)

@model("cube_50")
def _(p): prism(p, [(-25, -25), (25, -25), (25, 25), (-25, 25)], 50)

@model("cylinder_20x40")
def _(p): prism(p, circle(10), 40)

@model("pillar_10x10x60")
def _(p): prism(p, [(-5, -5), (5, -5), (5, 5), (-5, 5)], 60)

@model("plate_80x80x2")
def _(p): prism(p, rounded_rect(80, 80, 6), 2)

@model("hex_block_50x20")
def _(p): prism(p, circle(25, 6), 20)

@model("pyramid_40x30")
def _(p): solid_of_revolution(p, [(40 / math.sqrt(2), 0), (0, 30)], n=4)

@model("sphere_30")
def _(p): solid_of_revolution(p, sphere_profile(15))

@model("mini_figure_25x50")
def _(p): solid_of_revolution(p, [(0, 0), (12.5, 0), (12.5, 2), (9, 6), (7, 30), (4, 32)] + [(r, z) for r, z in sphere_profile(9, 32)[1:]])

@model("tall_cylinder_40x80")
def _(p): prism(p, circle(20), 80)


def main():
    out = sys.argv[1] if len(sys.argv) > 1 else "models"
    os.makedirs(out, exist_ok=True)
    for name, fn in MODELS.items():
        path = os.path.join(out, name + ".stl")
        with open(path, "w") as f:
            f.write(f"solid {name}\n")
        fn(path)
        with open(path, "a") as f:
            f.write(f"endsolid {name}\n")
        print("wrote", path)


if __name__ == "__main__":
    main()
