<template>
  <div ref="host" class="twin">
    <div v-if="!machines.length" class="empty">当前范围没有设备</div>
    <div v-else-if="failed" class="fallback">
      <span>WebGL 不可用 · 设备列表</span>
      <button v-for="m in visible" :key="m.id" @click="select(m)"
        >{{ m.name }} · {{ label(m) }}</button
      >
    </div>
    <div v-if="machines.length" class="legend">
      <span>示意布局 · 拖动旋转 / 滚轮缩放</span>
      <button v-if="pages > 1" @click="page = (page + 1) % pages"
        >设备 {{ page + 1 }} / {{ pages }} ›</button
      >
      <button v-if="alarms.length" @click="focusStation(alarms[0])">定位预警</button
      ><button @click="reset">复位视角</button>
    </div>
    <div v-if="selected" class="details">
      <strong :style="{ color: color(selected) }">{{ label(selected) }}</strong>
      {{ selected.code }} · {{ selected.name }} <span v-if="summary">{{ summary }}</span>
      <button v-if="selected.stationId" @click="emit('station', selected.stationId)"
        >工位任务 ›</button
      >
      <span v-else>未绑定工位</span>
    </div>
    <div v-else-if="machines.length" class="details">
      <b style="color: #3deac1">● 生产</b>　<b style="color: #92a8bf">● 停机</b>　<b
        style="color: #ffc067"
        >● 维护</b
      >　<b style="color: #ff637e">● 安灯</b>　点击设备查看
    </div>
  </div>
</template>
<script setup lang="ts">
import { buildHall, buildCell } from './factory'
import * as THREE from 'three'
import { OrbitControls } from 'three/examples/jsm/controls/OrbitControls.js'
import type { Machine } from '@/api/mes/dashboard'
const props = defineProps<{
  machines: Machine[]
  alarms: number[]
  paused: boolean
  focus?: number
  tasks?: { workstationId: number; producedQuantity: number | string; quantity: number | string }[]
}>()
const emit = defineEmits<{ station: [id: number] }>()
const host = ref<HTMLElement>()
const failed = ref(false)
const page = ref(0)
const pages = computed(() => Math.ceil(props.machines.length / 12))
const visible = computed(() => props.machines.slice(page.value * 12, page.value * 12 + 12))
const selectedId = ref<number>()
const selected = computed(() => visible.value.find((m) => m.id === selectedId.value))
const select = (m: Machine) => {
  selectedId.value = m.id
}
const alarm = (m: Machine) => !!m.stationId && props.alarms.includes(m.stationId)
const label = (m: Machine) =>
  alarm(m) ? '活动安灯' : m.status === 2 ? '生产中' : m.status === 3 ? '维护中' : '停机'
const color = (m: Machine) =>
  alarm(m) ? '#ff526f' : m.status === 2 ? '#35efbc' : m.status === 3 ? '#ffb547' : '#8296b0'
const summary = computed(() => {
  const rows = props.tasks?.filter((t) => t.workstationId === selected.value?.stationId) || []
  return rows.length
    ? '任务产量 ' +
        rows.reduce((n, t) => n + Number(t.producedQuantity), 0).toLocaleString() +
        ' / ' +
        rows.reduce((n, t) => n + Number(t.quantity), 0).toLocaleString()
    : ''
})
let zoomTo = (_id: number) => {}
function focusStation(station: number) {
  const index = props.machines.findIndex((m) => m.stationId === station)
  if (index < 0) return
  page.value = Math.floor(index / 12)
  selectedId.value = props.machines[index].id
  zoomTo(index % 12)
}
watch(
  () => props.focus,
  (id) => {
    if (id) focusStation(id)
  }
)
let reset = () => {}
let dispose = () => {}
watch(
  () => props.machines.map((m) => m.id).join(','),
  () => {
    page.value = 0
    selectedId.value = undefined
  }
)
onMounted(() => {
  const el = host.value!
  watch(page, () => {
    if (!selected.value) reset()
  })
  let renderer: THREE.WebGLRenderer
  try {
    renderer = new THREE.WebGLRenderer({ alpha: true, antialias: true })
  } catch {
    failed.value = true
    return
  }
  renderer.setPixelRatio(Math.min(1.6, devicePixelRatio))
  const canvas = renderer.domElement
  el.prepend(canvas)
  const scene = new THREE.Scene()
  const camera = new THREE.OrthographicCamera(-10, 10, 6, -6, 0.1, 100)
  const controls = new OrbitControls(camera, canvas)
  controls.enablePan = false
  controls.maxPolarAngle = Math.PI * 0.46
  controls.minZoom = 0.65
  controls.maxZoom = 3
  const goal = new THREE.Vector3()
  let zoomGoal = 1
  let moving = false
  controls.addEventListener('start', () => {
    moving = false
  })
  zoomTo = (i) => {
    const n = visible.value.length
    const cols = Math.min(n, 4) || 1
    goal.set(
      ((i % cols) - (cols - 1) / 2) * 3.65,
      1,
      (Math.floor(i / cols) - (Math.ceil(n / cols) - 1) / 2) * 3.2
    )
    zoomGoal = 2.3
    moving = true
  }
  reset = () => {
    moving = false
    selectedId.value = undefined
    camera.position.set(6, 15, 23)
    controls.target.set(0, 0.5, 0)
    camera.zoom = 1
    camera.updateProjectionMatrix()
    controls.update()
  }
  reset()
  if (props.focus) focusStation(props.focus)
  const resize = () => {
    const w = el.clientWidth,
      h = el.clientHeight
    if (!w || !h) return
    renderer.setSize(w, h)
    const aspect = w / h
    const half = Math.max(7.8, 12.8 / aspect)
    Object.assign(camera, { left: -half * aspect, right: half * aspect, top: half, bottom: -half })
    camera.updateProjectionMatrix()
  }
  const observer = new ResizeObserver(resize)
  observer.observe(el)
  resize()
  scene.add(new THREE.HemisphereLight(0xdafaff, 0x335781, 2))
  const sun = new THREE.DirectionalLight(0xffffff, 2.4)
  sun.position.set(4, 9, 6)
  scene.add(sun)
  const rim = new THREE.DirectionalLight(0x38cdff, 3)
  rim.position.set(-6, 4, -5)
  scene.add(rim)
  const cube = new THREE.BoxGeometry()
  const paints = new Map<string, THREE.MeshStandardMaterial>()
  function box(
    parent: THREE.Object3D,
    tint: string | THREE.Material,
    x: number,
    y: number,
    z: number,
    w: number,
    h: number,
    d: number
  ) {
    if (typeof tint === 'string' && !paints.has(tint))
      paints.set(
        tint,
        new THREE.MeshStandardMaterial({ color: tint, roughness: 0.48, metalness: 0.25 })
      )
    const mesh = new THREE.Mesh(cube, typeof tint === 'string' ? paints.get(tint) : tint)
    mesh.position.set(x, y, z)
    mesh.scale.set(w, h, d)
    parent.add(mesh)
    return mesh
  }
  const moveCarts = buildHall(scene, box)
  const floor = box(scene, '#163248', 0, -0.13, 0, 15.5, 0.24, 10)
  const grid = new THREE.GridHelper(15, 30, 0x39889d, 0x24526a)
  grid.scale.z = 0.65
  scene.add(grid)
  const rails = [-7.4, 7.4].map((x) => box(scene, '#27b3d9', x, 0.015, 0, 0.055, 0.025, 9.5))
  const units = Array.from({ length: 12 }, () => {
    const group = new THREE.Group()
    scene.add(group)
    const lamp = new THREE.MeshBasicMaterial()
    const steel = '#7595ac',
      enamel = '#b8d3dc',
      dark = '#122437'
    box(group, dark, 0, 0.14, 0, 2.72, 0.28, 1.95)
    box(group, steel, 0, 0.46, 0, 2.54, 0.4, 1.76)
    box(group, enamel, 0, 1.19, -0.24, 2.5, 1.18, 1.2)
    box(group, '#18394b', -0.24, 1.21, 0.38, 1.6, 0.85, 0.08)
    box(group, '#19627a', -0.24, 1.25, 0.43, 1.44, 0.61, 0.05)
    box(group, steel, -0.24, 1.21, 0.48, 0.06, 0.88, 0.07)
    box(group, dark, 0.91, 1.26, 0.5, 0.48, 0.78, 0.32)
    box(group, lamp, 0.91, 1.39, 0.67, 0.34, 0.25, 0.02)
    box(group, dark, 1.03, 1.97, -0.4, 0.08, 0.38, 0.08)
    box(group, lamp, 1.03, 2.22, -0.4, 0.19, 0.32, 0.19)
    box(group, lamp, 0, 0.28, 0.99, 2.5, 0.055, 0.04)
    box(group, dark, 0, 0.69, 0.83, 2.7, 0.08, 0.56)
    const arm = buildCell(group, box)
    const marker = box(group, '#24cdff', 0, 0.03, 0, 3.12, 0.045, 2.45)
    return { group, lamp, arm, marker, phase: 0 }
  })
  let down = [0, 0]
  canvas.onpointerdown = (e) => {
    down = [e.clientX, e.clientY]
  }
  const pick = (e: MouseEvent) => {
    const r = canvas.getBoundingClientRect()
    const ray = new THREE.Raycaster()
    ray.setFromCamera(
      new THREE.Vector2(
        ((e.clientX - r.left) * 2) / r.width - 1,
        1 - ((e.clientY - r.top) * 2) / r.height
      ),
      camera
    )
    const hit = ray.intersectObjects(
      units.filter((u) => u.group.visible).map((u) => u.group),
      true
    )[0]
    const index = units.findIndex((u) => u.group === hit?.object.parent)
    return visible.value[index]
  }
  canvas.onclick = (e) => {
    if (Math.hypot(e.clientX - down[0], e.clientY - down[1]) <= 5) selectedId.value = pick(e)?.id
  }
  canvas.onmousemove = (e) => {
    if (e.buttons) return
    const m = pick(e)
    canvas.title = m ? m.code + ' · ' + m.name + ' · ' + label(m) : ''
  }
  const reduced = matchMedia('(prefers-reduced-motion: reduce)')
  let motion = 0
  let last = -100
  renderer.setAnimationLoop((time) => {
    if (time - last < 32 || !el.clientWidth || document.hidden) return
    const elapsed = props.paused || reduced.matches ? 0 : Math.min(time - last, 80)
    motion += elapsed
    moveCarts(motion)
    if (moving) {
      const old = controls.target.clone()
      const k = reduced.matches ? 1 : 0.14
      controls.target.lerp(goal, k)
      camera.position.add(controls.target.clone().sub(old))
      camera.zoom += (zoomGoal - camera.zoom) * k
      camera.updateProjectionMatrix()
      controls.update()
      if (controls.target.distanceTo(goal) < 0.01 && Math.abs(camera.zoom - zoomGoal) < 0.01)
        moving = false
    }
    last = time
    const n = visible.value.length,
      cols = Math.min(n, 4) || 1,
      rows = Math.ceil(n / cols)
    floor.scale.z = rows * 3.2 + 0.4
    rails.forEach((rail) => (rail.scale.z = rows * 3.2))
    grid.scale.z = (rows * 3.2) / 15
    units.forEach(({ group, lamp, arm, marker }, i) => {
      const m = visible.value[i]
      group.visible = !!m
      if (!m) return
      group.position.set(
        ((i % cols) - (cols - 1) / 2) * 3.65,
        0,
        (Math.floor(i / cols) - (rows - 1) / 2) * 3.2
      )
      lamp.color.set(color(m))
      if (alarm(m) && !reduced.matches)
        lamp.color.multiplyScalar(0.7 + 0.3 * Math.sin(motion / 220))
      if (m.status === 2) units[i].phase += elapsed / 3800
      arm(units[i].phase + i * 0.17)
      marker.visible = selectedId.value === m.id
    })
    renderer.render(scene, camera)
  })
  dispose = () => {
    observer.disconnect()
    renderer.setAnimationLoop(null)
    controls.dispose()
    cube.dispose()
    grid.geometry.dispose()
    grid.material.dispose()
    paints.forEach((m) => m.dispose())
    units.forEach((u) => u.lamp.dispose())
    renderer.dispose()
    renderer.forceContextLoss()
    canvas.remove()
  }
})
onBeforeUnmount(() => dispose())
</script>
<style scoped>
.twin {
  position: relative;
  flex: 1;
  min-height: 0;
  overflow: hidden;
  background: radial-gradient(ellipse at center, #123957, #061623 72%);
}

.twin :deep(canvas) {
  position: absolute;
  inset: 0;
  cursor: grab;
}

.legend,
.details {
  position: absolute;
  right: 10px;
  left: 10px;
  display: flex;
  font-size: 11px;
  color: #a4c9df;
  align-items: center;
  gap: 8px;
  flex-wrap: wrap;
}

.legend {
  top: 6px;
}

.legend span {
  margin-right: auto;
}

.details {
  bottom: 6px;
  justify-content: center;
  padding: 5px;
  background: #051425dc;
  border-radius: 5px;
}

button {
  padding: 3px 7px;
  color: #93e8ff;
  cursor: pointer;
  background: #113042;
  border: 1px solid #285672;
  border-radius: 4px;
}

.empty,
.fallback {
  position: absolute;
  inset: 40px 10px;
  display: flex;
  align-items: center;
  justify-content: center;
  flex-wrap: wrap;
  gap: 6px;
  overflow: auto;
}
</style>
