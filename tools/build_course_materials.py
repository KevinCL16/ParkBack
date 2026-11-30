"""Create the editable course report and presentation from the final technical record."""
from pathlib import Path
import json
import re
from docx import Document
from docx.enum.text import WD_ALIGN_PARAGRAPH
from docx.oxml import OxmlElement
from docx.oxml.ns import qn
from docx.shared import Inches as DI, Pt as DP, RGBColor as DC
from pptx import Presentation
from pptx.dml.color import RGBColor as PC
from pptx.enum.shapes import MSO_SHAPE
from pptx.enum.text import MSO_ANCHOR
from pptx.util import Inches as I, Pt
from PIL import Image

ROOT = Path(__file__).resolve().parents[1]
OUT = ROOT / "output/ParkBack-Final"
OUT.mkdir(parents=True, exist_ok=True)
record = (ROOT / "docs/ParkBack_Technical_Record.md").read_text(encoding="utf-8")
data = json.loads((ROOT / "results/route-generalization/report.json").read_text())
rows = [line.strip("|").split("|") for line in record.splitlines()
        if re.match(r"^\| (Ordinary|Relative|Adaptive) \| (Recorded|Learned) \|", line)]
rows = [[v.strip() for v in row] for row in rows]
assert len(rows) == 6
for heading, step, rms, avg, worst, hits in rows:
    mode = "compass" if heading == "Ordinary" else heading.lower()
    m = data["summary"][f"{'fixed' if step == 'Recorded' else 'learned'}_{mode}"]
    assert [rms, avg, worst] == [f"{m[k]:.2f}" for k in ("rms_mean_m","endpoint_mean_m","endpoint_max_m")]
    assert hits == f"{m['within_5m']}/{m['route_count']}"
AUTHOR = "Zhiyu Yang"
COURSE = "CS 6301 Mobile Computing  /  The University of Texas at Dallas"
NAVY, TEAL, LIGHT, WHITE, MUTED, ORANGE = "142F40", "126D63", "ECF4F2", "FFFFFF", "456273", "AF542C"


def build_report():
    doc = Document()
    doc.core_properties.author = AUTHOR
    doc.core_properties.title = "ParkBack | Retracing a parking route with a smartphone"
    sec = doc.sections[0]
    sec.page_width, sec.page_height = DI(8.5), DI(11)
    sec.left_margin, sec.right_margin = DI(.83), DI(.83)
    sec.top_margin, sec.bottom_margin = DI(.83), DI(.77)
    std = doc.styles["Normal"]
    std.font.name, std.font.size, std.font.color.rgb = "Calibri", DP(11.5), DC.from_string(NAVY)
    std.paragraph_format.space_after = DP(6)
    std.paragraph_format.line_spacing = 1.12
    for name, size, color in (("Title",34,NAVY),("Heading 1",23,NAVY),("Heading 2",14,TEAL)):
        s = doc.styles[name]
        s.font.name, s.font.size, s.font.color.rgb = "Calibri", DP(size), DC.from_string(color)
        s.paragraph_format.space_before, s.paragraph_format.space_after = DP(7), DP(5)
    header = sec.header.paragraphs[0]
    header.add_run("PARKBACK     /     MOBILE COMPUTING").font.size = DP(9)
    footer = sec.footer.paragraphs[0]
    footer.alignment = WD_ALIGN_PARAGRAPH.RIGHT
    footer.add_run("Zhiyu Yang     ·     CS 6301     /     ").font.size = DP(9)
    field = OxmlElement("w:fldSimple")
    field.set(qn("w:instr"), "PAGE")
    footer._p.append(field)
    def h(s): doc.add_heading(s, 2)
    def page(s):
        doc.add_page_break()
        doc.add_heading(s, 1)
    def p(s): doc.add_paragraph(s)
    def table(headers, body):
        t = doc.add_table(rows=0, cols=len(headers))
        t.style = "Light Shading Accent 1"
        for i,row in enumerate([headers,*body]):
            cells = t.add_row().cells
            for cell,value in zip(cells,row):
                para=cell.paragraphs[0]
                para.paragraph_format.space_after = DP(3)
                run=para.add_run(str(value))
                run.font.size,run.bold=DP(10),i==0
                run.font.color.rgb=DC.from_string(WHITE if i==0 else NAVY)
                bg=OxmlElement("w:shd")
                bg.set(qn("w:fill"),TEAL if i==0 else LIGHT if i%2 else WHITE)
                cell._tc.get_or_add_tcPr().append(bg)
    def fig(path,width,caption):
        para=doc.add_paragraph()
        para.alignment=WD_ALIGN_PARAGRAPH.CENTER
        para.paragraph_format.space_after=DP(2)
        para.add_run().add_picture(str(ROOT/path),width=DI(width))
        run=doc.add_paragraph().add_run(caption)
        run.italic,run.font.size=True,DP(9)
    doc.add_heading("ParkBack",0)
    doc.add_heading("Retracing a parking route with a smartphone",1)
    p(f"{AUTHOR}   |   {COURSE}")
    p("Final project report   ·   Android 1.0.0")
    h("Abstract")
    p("A driver may remember the elevator they used and still have trouble identifying the aisle or level where they parked. ParkBack records the walk from the car to the exit and displays the reversed route when the driver returns. A handheld Android phone estimates horizontal displacement from steps and heading, and vertical displacement from air pressure. The driver sees a single heading-up 3D view. The garage workflow operates offline.")
    p("We evaluated three heading policies with two step-length policies on four linked return pairs. The released policy selects a heading estimate using the portion already walked. Combined with the recorded step-length settings, it yielded a mean horizontal endpoint disagreement of 2.60 m and a maximum of 4.85 m. A GPS-supervised step-length model reduced mean along-route disagreement from 3.32 to 3.18 m but increased the maximum endpoint gap to 5.60 m. We selected the first configuration because the driving use case emphasizes the last few metres.")
    h("What counts as finding the car?")
    p("The operational goal is to reach the correct level and aisle within roughly five metres of the vehicle, where the driver can recognize it or use the key fob. The recorded evaluation measures agreement between a saved inertial route and a live return estimate. Surveyed car coordinates and independently observed arrival decisions would be needed to measure the operational success rate.")
    h("Contributions")
    p("The project delivers an Android sensor logger and return navigator, an outdoor calibration and machine-learning pipeline, and a chronological replay harness that tests navigation decisions using the same Kotlin algorithms shipped on the phone.")

    page("1   From phone events to a 3D return route")
    h("Capture and coordinate frame")
    p("The driver holds the phone flat, screen up, with its top edge pointing forward. SensorManager supplies monotonic nanosecond timestamps for orientation, acceleration, angular rate, magnetic field, step and pressure events. A worker writes raw events to private storage. The app saves each session separately and records the identifier of the outbound walk in the return archive. It can reconstruct older sessions locally and export a chosen recording through Android’s file picker.")
    p("For a detected step of length L and azimuth θ clockwise from north, the horizontal displacement is (L sin θ, L cos θ) in local east and north coordinates. We project the phone’s top edge onto the horizontal plane and interpolate headings across the north boundary. Bounded accelerometer evidence can recover early steps when the hardware detector starts late. A three-second pressure baseline and a one-second low-pass filter estimate relative height. Pressure can update height while planar position stays fixed.")
    h("Return from the same exit")
    p("The last outbound point becomes the return origin. Reversing the outbound sequence preserves its turns and signed height changes. The map rotates with the handset and places its position below screen center. A saved walk can also be replayed with the camera oriented along the direction of travel. If pressure is unavailable, the app displays the planar route.")
    fig("results/garage-stairs-ui/garage-heading-up.png",5.4,"Figure 1. Desktop rendering of the Android view at 88.5 s in an actual garage recording. The return and saved car are both about 4.5 m above the exit at this instant. The newer camera makes the final rise visible.")

    page("2   Learning step length from outdoor GPS")
    p("The length of a pedestrian’s step varies with pace. We first tested a fourth-root acceleration-amplitude heuristic inspired by Weinberg [1]. It was sensitive to the scale coefficient. A linked outdoor pair produced uncalibrated mean estimates of 0.610 and 0.607 m/step, while matched GPS-window estimates were 0.684 and 0.679 m/step. A later O1 calibration walk yielded 0.741 m/step from 173.324 m of GPS displacement and 234 matched hardware steps.")
    h("Supervision and inference")
    p("For each qualifying near-straight outdoor window, the training target was GPS chord distance divided by the number of hardware steps. We rejected poor or discontinuous GPS fixes and windows without sustained walking. At each hardware step, the predictors were cadence and the fourth root of the difference between the 95th and 5th percentiles of acceleration magnitude over the preceding 0.8 s. A ridge regression with two standardized predictors and an intercept was trained on 32 windows from five recordings in four route groups. Outbound and return recordings from a linked group stayed together.")
    p("The fitted coefficients are embedded in the Android application. In the learned branch, the tracker uses only past IMU samples, clips a prediction to 0.35–1.10 m and falls back to the recorded step length when its inputs are unavailable. The indoor return experiment included this model in real time.")
    h("A separate outdoor route")
    table(["O2 measurement","Calibrated fixed","Learned"],[
        ["Window distance MAE (5 windows)","0.80 m","1.13 m"],
        ["GPS-aligned path RMSE (162 fixes)","4.60 m","5.48 m"],
        ["Residual at last scored GPS fix","3.48 m","1.70 m"]])
    p("The model improved the final residual on O2 while increasing both whole-path and window errors. GPS supplied an outdoor reference with its own uncertainty. This result motivated testing step length jointly with heading on actual garage returns.")

    page("3   Choosing a heading while walking")
    p("Steel and local magnetic disturbances can affect a magnetically referenced orientation. Android’s Game Rotation Vector supplies relative rotations without a magnetic north reference and can drift [2]. The two estimates failed differently on two successive garage routes. Ordinary heading gave a 7.18 m endpoint gap on the first route and 1.05 m on the next. Relative heading gave 4.85 m and 6.21 m respectively.")
    h("A decision based on the walked prefix")
    p("The app integrates both hypotheses in parallel when the necessary streams are available. Starting at 15 m, it compares each live path with its own reversed outbound estimate on a 2 m spatial grid. Checks repeat every 5 m. A candidate must have RMS disagreement at most 2.8 m, improve on the other candidate by at least 0.55 m, and have at most 78% of its error. Two successive checks must agree before the choice is locked. The selector stops checking after 50 m and keeps the final 8 m of the reference outside its selection region.")
    p("The common display layer also limits drift on locally consistent straight stretches. A 24 m window compares recent heading changes and relative heights to candidate stretches on the saved route. Two unambiguous, forward-moving matches may gradually shift the horizontal display, capped at 0.35 m per step and 7 m total. This allows a distinctive turn and ramp sequence to support a position update.")
    h("Evaluation protocol")
    p("The retained archive comprises 16 real sessions on one Samsung SM-S936U, totalling 32.94 minutes. Six outdoor sessions contain GPS. The final factorial comparison uses four linked, GPS-free pairs. Two pairs contain both heading streams and two exercise the fallback. We replayed time-ordered events at the 250 ms UI interval. For each pair, RMS is computed at common one-metre distance samples starting at 10 m, using the positions first displayed during the walk. Endpoint gap is the horizontal separation between the last return position and the car node in the outbound estimate.")

    page("4   Garage replay results")
    table(["Heading","Step length","Mean route RMS","Mean end gap","Worst end gap","≤5 m"],rows)
    p("Table 1. Distances are metres. Each route contributes equal weight to the averages. The recorded setting reuses the step policy from the original export; new garage recordings use the calibrated or default fixed setting.")
    h("The same rule chose opposite headings")
    p("On the most recent route the selector retained ordinary heading at 20 m and the endpoint gap fell from 6.21 to 1.05 m. On the previous route it selected relative heading at 30 m and retained the 4.85 m endpoint gap. Waiting for evidence increased that route’s along-path RMS from 1.39 to 2.04 m on the common scoring grid. The older pairs finished at 2.11 and 2.39 m. Across 12 deliberately swapped route pairs with each step policy, no switch to relative heading occurred. Only two swapped pairings contained both heading streams.")
    fig("results/route-generalization/garage-combinations.png",6.0,"Figure 2. Endpoint gaps by recorded return pair. The dashed line is the development target for horizontal agreement. The two older pairs exercise the ordinary-heading fallback.")

    page("5   Interpretation and field validation")
    h("What changed during development")
    p("The first prototype logged IMU data and reconstructed a planar walk after recording. Moving reconstruction onto the phone made two recurring errors visible. First, the hardware step detector could start late. Recovering 13 early steps reduced one outdoor loop’s gap from 13.73 to 6.51 m, but full-distance recovery worsened GPS path error on a second walk. Second, a fixed 3D camera made planar depth and elevation almost cancel on a garage staircase. During a recorded 1.61 m rise, the original view showed only 1.62 dp of vertical separation. A heading-up rendering of the same segment gave 39.45 dp.")
    p("These observations led to conservative startup weighting, unified height and route visualization, and an adaptive heading decision. The final app presents two primary actions for saving a parking route and retracing it. Persistent history lets the driver return to an earlier outbound walk.")
    h("What four returns establish")
    p("Recorded step length with adaptive heading produced the smallest mean and worst endpoint disagreement among the six combinations. Learned step length with adaptive heading produced the smallest mean along-route RMS. Two independently estimated paths can agree even when both drift away from the physical walkway. All four pairs informed development and only two could exercise active heading selection. A prospective study would freeze the APK, use unseen garages and phones, and record the actual level, aisle and distance at the first claimed arrival.")
    h("References")
    p("[1] H. Weinberg. Using the ADXL202 in Pedometer and Personal Navigation Applications. Analog Devices, Application Note AN-602, 2002.")
    p("[2] Android Developers. Position sensors, “Use the game rotation vector sensor.” developer.android.com/develop/sensors-and-location/sensors/sensors_position")
    h("Author and tooling")
    p("Zhiyu Yang collected the field recordings. Codex assisted with implementation, replay analysis and drafting. The accompanying technical record identifies the input groups, model, metrics, version history and supporting artifacts.")
    doc.save(OUT / "ParkBack_Final_Report.docx")


def build_deck():
    prs=Presentation()
    prs.slide_width, prs.slide_height=I(13.333),I(7.5)
    prs.core_properties.author=AUTHOR
    prs.core_properties.title="ParkBack | Finding a parked car with smartphone sensors"
    def box(s,x,y,w,h,fill):
        b=s.shapes.add_shape(MSO_SHAPE.RECTANGLE,I(x),I(y),I(w),I(h))
        b.fill.solid(); b.fill.fore_color.rgb=PC.from_string(fill); b.line.fill.background()
        return b
    def txt(s,text,x,y,w,h,size=22,color=NAVY,bold=False):
        t=s.shapes.add_textbox(I(x),I(y),I(w),I(h)).text_frame
        t.word_wrap=True
        t.margin_left=t.margin_right=I(.015)
        t.margin_top=t.margin_bottom=0
        for i,line in enumerate(text.split("\n")):
            p=t.paragraphs[0] if i==0 else t.add_paragraph()
            p.text=line; p.font.name="Calibri";p.font.size=Pt(size);p.font.bold=bold;p.font.color.rgb=PC.from_string(color)
    def pic(s,name,x,y,w,h):
        path=ROOT/name
        with Image.open(path) as im: a,b=im.size
        ratio=min(w/a,h/b); sw,sh=a*ratio,b*ratio
        s.shapes.add_picture(str(path),I(x+(w-sw)/2),I(y+(h-sh)/2),I(sw),I(sh))
    def slide(title,section,notes,dark=False):
        s=prs.slides.add_slide(prs.slide_layouts[6]);s.background.fill.solid()
        s.background.fill.fore_color.rgb=PC.from_string(NAVY if dark else WHITE)
        c=WHITE if dark else NAVY
        txt(s,section.upper(),.55,.36,11,.3,13,"AFDFD2" if dark else TEAL,True)
        txt(s,title,.55,.84,12.25,1.1,35,c,True)
        txt(s,"ParkBack     /     CS 6301",.56,7.12,8,.23,11,"BED4D8" if dark else MUTED)
        txt(s,str(len(prs.slides)),12.15,7.12,.55,.23,11,"BED4D8" if dark else MUTED)
        s.notes_slide.notes_text_frame.text=notes
        return s
    def point(s,title,body,x,y,w):
        txt(s,title,x,y,w,.46,22,TEAL,True)
        txt(s,body,x,y+.52,w,1.25,19)
    s=slide("ParkBack","Final project","Introduce the practical target. After parking in an unfamiliar garage I can usually recognize the car, or use my key fob, once I reach the right aisle and level. The hard part is getting back to that vicinity from the exit. I built an Android app that records the outbound walk and uses the phone’s sensors to retrace it. The results I will show come from real recordings replayed through the app.",True)
    txt(s,"Finding a parked car with\nsmartphone sensors",.55,2.0,8,2,36,WHITE)
    txt(s,AUTHOR+"\n"+COURSE,.57,5.5,12,1,20,"C7E7E1")
    box(s,9.2,2.0,.08,2.65,"F5B66B");txt(s,"Offline\n3D return\nAndroid",9.52,2.15,3.1,2.1,26,"E0F2E9",True)
    s=slide("One walk saves the way back","The user experience","At the car, I tap Record parking route and hold the phone flat with its top edge forward. I save the walk at a recognizable exit. Later, from that same exit, I tap Find car. The blue route shows the way back and the orange arrow is my estimated position. Height matters because two aisles on adjacent floors can share almost identical horizontal coordinates. These are the same two actions on the final user-facing home screen.")
    for i,(a,b,c) in enumerate([("At the car","Record parking route","Hold the phone flat, top edge forward."),("At the exit","Save the route","The app stores this walk on the phone."),("Coming back","Find car","Follow the saved 3D route from the same exit.")]):
        x=.55+i*4.14;box(s,x,2.15,3.9,3.55,LIGHT)
        txt(s,a,x+.22,2.48,3.45,.5,18,TEAL,True);txt(s,b,x+.22,3.23,3.45,.8,26,NAVY,True)
        txt(s,c,x+.22,4.27,3.42,1,19,MUTED)
    s=slide("Field walks changed the design","Development history","The first version answered a software question: could the timestamps reconstruct a known L? My first outdoor walk made live feedback important. Later walks revealed delayed step events, different errors on two routes, and the need to preserve unexported recordings. Garage tests exposed a frozen progress estimate and an almost invisible stair climb. Finally, two routes favored opposite heading sources. The owner release turns these experiments into two main actions.")
    for i,(version,change) in enumerate([
        ("0.1–0.4","Logger → on-phone reconstruction → live path and height"),
        ("0.5–0.6.6","3D return, GPS calibration, startup recovery and persistent history"),
        ("0.6.7–0.6.10","Progress recovery, GPS-supervised step model and sensor diagnostics"),
        ("0.6.11–0.6.14","Visual return, height-aware matching and heading-up stairs"),
        ("0.6.15–1.0","Two heading hypotheses, cross-route comparison and driver workflow"),
    ]):
        y=1.98+i*.88
        box(s,.59,y,2.25,.67,TEAL)
        txt(s,version,.73,y+.1,2,.45,17,WHITE,True)
        txt(s,change,3.12,y+.07,9.44,.61,20)
    s=slide("Each step adds one displacement","Reconstruction","The logger preserves sensor timestamps in elapsed nanoseconds. At each step, I project the top edge of the phone into the horizontal plane and estimate a direction. Multiplying a step length by that direction gives one small east–north displacement. Pressure supplies relative height independently. To build a return reference, I reverse the recorded points and place the garage exit at the origin. No floor-height database or garage map is needed.")
    for x,title,description in [(.55,"Step","Hardware events, with bounded startup recovery."),(4.72,"Heading","Rotation Vector or relative turns in the same initial frame."),(8.87,"Height","Barometric change relative to the starting point.")]:
        point(s,title,description,x,2.2,3.7)
    box(s,.56,4.48,12.15,1.28,NAVY);txt(s,"Δeast = L sin θ       Δnorth = L cos θ",.90,4.83,11.3,.75,27,WHITE,True)
    s=slide("A staircase nearly disappeared on screen","A field failure","This is a desktop replay of the Android view using an actual garage walk. From 83.25 to 88.50 seconds the pressure estimate rose from 2.87 to 4.48 metres. The old camera projected forward travel downward, almost cancelling the rise. The two points appeared only 1.62 density-independent pixels apart. Turning the camera to face the walking direction made the separation 39.45 dp. The height estimate itself did not change.")
    pic(s,"results/garage-stairs-ui/garage-heading-up.png",.45,1.8,8.15,4.98)
    point(s,"1.61 m rise","Recorded pressure change over 5.25 seconds.",8.92,2.15,3.75)
    point(s,"1.62 → 39.45 dp","Vertical separation of the same two trail points.",8.92,4.30,3.7)
    s=slide("GPS teaches a step-length model outdoors","Machine learning","I matched near-straight GPS segments with hardware step events. GPS distance divided by the count gives an average length label for that window. Five recordings in four development groups supplied 32 windows. A ridge regression learned how cadence and a trailing acceleration-amplitude feature relate to length. On the phone, each prediction uses samples that have already arrived. The garage inference path needs no GPS. O2 was reserved from model fitting.")
    point(s,"Training label","GPS chord length ÷ matched hardware steps",.6,2.10,5.7)
    point(s,"Inputs at each step","Cadence and acceleration spread over the previous 0.8 seconds",.6,4.25,5.8)
    box(s,7.15,2.1,5.53,3.95,LIGHT)
    txt(s,"32",7.46,2.46,4.6,1.1,60,TEAL,True)
    txt(s,"training windows\n5 recordings · 4 route groups",7.5,3.74,4.83,1.65,23)
    s=slide("A better endpoint can hide a worse walk","Outdoor holdout O2","On the held-out O2 walk the learned model brought the last scored point closer to phone GPS. Looking across all 162 matched fixes changes the story. The fixed step length has lower whole-route RMS error, and it also has lower distance error over the five scoring windows. These metrics answer different questions. That is why I tested step length jointly with heading in garage returns before choosing the default.")
    pic(s,"results/final-corpus/o2_overlay.png",.5,1.85,6.9,4.97)
    point(s,"4.60 → 5.48 m","Whole-path GPS RMSE, fixed to learned step length.",7.63,2.31,5.0)
    point(s,"3.48 → 1.70 m","Residual at the last scored GPS fix.",7.63,4.35,5.0)
    s=slide("Different routes favored different headings","Garage heading selection","On one return the ordinary heading produced a 7.18 m endpoint gap and relative heading reduced it to 4.85. On the next route the ranking reversed. Relative heading drifted to 6.21 m while ordinary heading finished at 1.05. The app now starts with ordinary heading and computes both estimates when available. It compares only the portion already walked against the reversed outbound track and requires two consistent checks before locking a choice.")
    for i,(label,a,b) in enumerate([("Earlier return","7.18 m ordinary","4.85 m relative"),("New route","1.05 m ordinary","6.21 m relative")]):
        x=.58+i*6.20;box(s,x,2.13,5.95,2.62,LIGHT);txt(s,label,x+.23,2.35,5.3,.4,19,TEAL,True)
        txt(s,a+"\n"+b,x+.24,3.02,5.1,1.55,25)
    txt(s,"Check the walked prefix every 5 m, beginning at 15 m.",.6,5.40,12,.8,24,NAVY,True)
    s=slide("Six combinations on four linked returns","Controlled comparison","Rows combine each heading policy with the recorded or learned step-length policy. The same step events are retained. The mean along-route column averages each route’s RMS disagreement with its own reversed outbound estimate. The final column counts endpoint gaps no larger than five metres. Two older pairs lacked the extra heading stream, so they exercise the fallback. These are four development pairs, not four independent successful car-finding trials.")
    headers=["Heading","Step length","Mean route RMS","Worst end gap","Within 5 m"]
    table=s.shapes.add_table(7,5,I(.59),I(2.06),I(12.15),I(3.85)).table
    for k,wd in enumerate([2.24,2.19,3.07,2.59,2.06]):table.columns[k].width=I(wd)
    for i,row in enumerate([headers]+[[v[0],v[1],v[2]+" m",v[4]+" m",v[5]] for v in rows]):
        for j,v in enumerate(row):
            cell=table.cell(i,j);cell.text=v;cell.fill.solid();cell.fill.fore_color.rgb=PC.from_string(NAVY if i==0 else "BDE4D9" if i==3 else LIGHT if i%2 else WHITE)
            cell.vertical_anchor=MSO_ANCHOR.MIDDLE
            for pp in cell.text_frame.paragraphs:
                pp.font.name="Calibri";pp.font.size=Pt(18);pp.font.bold=i in (0,3);pp.font.color.rgb=PC.from_string(WHITE if i==0 else NAVY)
    txt(s,"Distances compare the live estimate with the saved route.",.61,6.20,12,.48,17,MUTED)
    s=slide("The release favors arrival near the car","Release decision","The adaptive heading and recorded step policy gave an average end gap of 2.60 metres and a worst case of 4.85. Its four endpoint gaps are shown here. With learned steps, mean along-route disagreement was lower by 0.14 metres, but the worst endpoint gap grew to 5.60 metres. For this use case I chose the endpoint tradeoff. The phone still contains the trained model and the replay harness exercises it in real time.")
    for i,(k,desc) in enumerate([("61bbe2ef","Newest route"),("edbf8064","Previous route"),("0bcad911","Earlier garage"),("f0d6213c","Early IMU pair")]):
        yy=2.0+i*.95;v=data["linked"][k]["fixed"]["adaptive"]["endpoint_m"]
        txt(s,desc,.62,yy+.06,2.6,.5,18);box(s,3.05,yy+.12,v*1.03,.34,TEAL);txt(s,f"{v:.2f} m",3.22+v*1.03,yy+.02,1.35,.55,18,NAVY,True)
    box(s,9.37,2,3.34,3.65,NAVY);txt(s,"4 / 4",9.65,2.45,2.75,1.18,44,WHITE,True)
    txt(s,"endpoint gaps\nwithin 5 m",9.67,3.78,2.57,1.3,21,"C7E7E1")
    s=slide("What the prototype demonstrates","Conclusion and demo","The product workflow is now Record parking route, Save at the exit, then Find car. I can demonstrate the same 3D view by opening a saved route from history. The project combines offline phone sensing, a genuinely trained step-length model and a route-dependent heading choice. The remaining test is a prospective field study: freeze this build, use new garages and phones, and record the real distance, aisle and level when the user first believes they have arrived. The full experimental history and code accompany the submission.",True)
    txt(s,"An offline Android return navigator with\nheading-up paths and relative height.",.62,2.1,12,1.65,30,WHITE,True)
    txt(s,"Field validation target",.65,4.05,7,.48,20,"AFDFD2",True)
    txt(s,"Correct level and aisle, within about 5 m of the actual vehicle.",.64,4.72,11.6,1.2,26,WHITE)
    prs.save(OUT/"ParkBack_Final_Presentation.pptx")


if __name__ == "__main__":
    build_report()
    build_deck()
