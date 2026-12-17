import * as THREE from 'three'

type Box = (
  parent: THREE.Object3D,
  tint: string | THREE.Material,
  x: number,
  y: number,
  z: number,
  w: number,
  h: number,
  d: number
) => THREE.Mesh
const amber = '#ff9237',
  steel = '#6585a1',
  dark = '#102334',
  aqua = '#45e0db'
export function buildHall(scene: THREE.Scene, box: Box) {
  // A clear perimeter lane separates the machine cells from the dispatch racks.
  box(scene, '#10263a', 0, -0.29, 0, 21, 0.3, 14.6)
  for (const x of [-10.3, 10.3]) {
    for (const z of [-7, 0, 7]) {
      box(scene, steel, x, 1.56, z, 0.17, 3.4, 0.17)
      box(scene, amber, x, 0.26, z, 0.33, 0.82, 0.33)
      box(scene, aqua, x, 3.26, z, 0.25, 0.08, 0.25)
    }
    box(scene, steel, x, 3.17, 0, 0.14, 0.15, 14.1)
    for (const z of [-6.6, 6.6]) box(scene, amber, 0, -0.12, z, 20.4, 0.024, 0.055)
  }
  for (const x of [-9.3, 9.3]) {
    box(scene, amber, x, -0.12, 0, 0.05, 0.02, 13.2)
    for (let i = -5; i <= 5; i++) box(scene, '#c0d1df', x * 0.92, -0.12, i, 0.055, 0.03, 0.45)
  }
  for (let x = -7; x <= 7; x += 2) {
    for (const dx of [-0.91, 0.91]) box(scene, steel, x + dx, 1, -6.4, 0.075, 2.3, 0.76)
    for (let tier = 0; tier < 3; tier++) {
      box(scene, amber, x, tier * 0.7, -6.4, 1.86, 0.08, 0.8)
      for (const dx of [-0.43, 0.43])
        if (tier + x + dx > -6)
          box(
            scene,
            tier === 1 ? '#3d98ae' : '#d5a66a',
            x + dx,
            tier * 0.7 + 0.3,
            -6.4,
            0.75,
            0.5,
            0.68
          )
    }
  }
  const lane = [
    [-8.6, -5.5],
    [8.6, -5.5],
    [8.6, 5.8],
    [-8.6, 5.8]
  ].map(([x, z]) => new THREE.Vector3(x, 0, z))
  const route = new THREE.CatmullRomCurve3(
    lane.flatMap((p, i) => [
      p.clone().lerp(lane[(i + 3) % 4], 0.07),
      p.clone().lerp(lane[(i + 1) % 4], 0.07)
    ]),
    true,
    'catmullrom',
    0.18
  )
  const carts = [0, 1].map(() => {
    const g = new THREE.Group()
    scene.add(g)
    box(g, dark, 0, 0.02, 0, 0.8, 0.25, 1.33)
    box(g, amber, 0, 0.21, 0, 0.86, 0.2, 1.4)
    box(g, aqua, 0, 0.22, 0.715, 0.55, 0.07, 0.04)
    const crate = box(g, '#4fbec7', 0, 0.56, 0, 0.68, 0.5, 0.95)
    for (const side of [-1, 1]) box(g, dark, side * 0.42, 0.04, 0, 0.06, 0.25, 0.91)
    return { g, crate }
  })
  return (motion: number) =>
    carts.forEach(({ g, crate }, i) => {
      const u = (motion / 29000 + i * 0.5) % 1
      g.position.copy(route.getPointAt(u))
      g.lookAt(route.getPointAt((u + 0.002) % 1))
      crate.visible = u < 0.68
    })
}

// Two rigid links meet at the elbow. Solve in the vertical plane of the rotating base.
export function buildCell(group: THREE.Group, box: Box) {
  const pivot = new THREE.Vector3(-1.36, 1.24, 0.68)
  box(group, dark, pivot.x, 0.89, pivot.z, 0.32, 0.63, 0.42)
  const shoulder = box(group, amber, 0, 0, 0, 0.19, 1, 0.19)
  const forearm = box(group, amber, 0, 0, 0, 0.14, 1, 0.14)
  const joint = box(group, dark, 0, 0, 0, 0.24, 0.24, 0.25)
  const grip = box(group, steel, 0, 0, 0, 0.23, 0.18, 0.23)
  const fingers = [-1, 1].map(() => box(group, dark, 0, 0, 0, 0.045, 0.26, 0.16))
  const parcel = box(group, '#f7c47b', 0, 0, 0, 0.32, 0.2, 0.29)
  const up = new THREE.Vector3(0, 1, 0)
  const link = (mesh: THREE.Mesh, start: THREE.Vector3, end: THREE.Vector3) => {
    mesh.position.lerpVectors(start, end, 0.5)
    mesh.scale.y = start.distanceTo(end)
    mesh.quaternion.setFromUnitVectors(up, end.clone().sub(start).normalize())
  }
  for (const z of [0.57, 1.09]) box(group, steel, 0, 0.75, z, 2.7, 0.06, 0.045)
  for (let i = 0; i < 11; i++)
    box(group, '#607f95', i * 0.24 - 1.2, 0.739, 0.83, 0.055, 0.014, 0.44)
  // The gripper lifts a blank from the feed pocket and sets it on the belt.
  return (time: number) => {
    const t = time % 1
    const smooth = (x: number) => {
      const a = Math.max(0, Math.min(1, x))
      return a * a * (3 - 2 * a)
    }
    const move = smooth((t - 0.12) / 0.24) - smooth((t - 0.57) / 0.31)
    const lift =
      smooth(t / 0.12) -
      smooth((t - 0.36) / 0.12) +
      smooth((t - 0.5) / 0.12) -
      smooth((t - 0.88) / 0.12)
    const tip = grip.position.set(
      -1.06 + 0.86 * move,
      1.12 + 0.54 * lift,
      0.83 + 0.28 * Math.sin(move * Math.PI)
    )
    const diff = tip.clone().sub(pivot)
    const normal = new THREE.Vector3(-diff.z, 0, diff.x).normalize()
    const offset = diff
      .clone()
      .cross(normal)
      .normalize()
      .multiplyScalar(-Math.sqrt(Math.max(0, 0.71 ** 2 - diff.lengthSq() / 4)))
    joint.position.lerpVectors(pivot, tip, 0.5).add(offset)
    link(shoulder, pivot, joint.position)
    link(forearm, joint.position, tip)
    fingers.forEach((f, i) => {
      f.position.copy(tip)
      f.position.y -= 0.15
      f.position.x += (i ? 1 : -1) * (t < 0.5 ? 0.18 : 0.24)
    })
    if (t < 0.5) parcel.position.copy(tip).y -= 0.27
    else parcel.position.set(-0.2 + 3 * (t - 0.5), 0.85, 0.83)
  }
}
