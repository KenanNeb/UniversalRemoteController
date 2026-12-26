package urc.core

/** What other programs call each key. Read by tools/build_irdb.py too, so the format stays `KEY: name | name …`. */
internal const val KEY_NAMES = """
POWER: power | pwr | onoff | powertoggle | poweronoff | tvpower | standby | powerstandby | power1 | onoffstandby | btnpower | keypower | powerbutton | onoffpower | stb | sleepwake | powerkey
POWER_ON: poweron | on | turnon | discreteon | keypoweron | pwron | tvon | lighton
POWER_OFF: poweroff | off | turnoff | discreteoff | keypoweroff | pwroff | tvoff | lightoff
SOURCE: source | input | inputs | sources | tvav | avtv | av | inputselect | src | inputsource | tvvideo | sourceinput | select source | keysource | tvinput | inputnext | sourcenext | nextinput | signal | avmode
UP: up | arrowup | cursorup | navup | dpadup | menuup | keyup | dirup | uparrow | upbutton
DOWN: down | arrowdown | cursordown | navdown | dpaddown | menudown | keydown | dirdown | downarrow | downbutton | dn
LEFT: left | arrowleft | cursorleft | navleft | dpadleft | menuleft | keyleft | dirleft | leftarrow
RIGHT: right | arrowright | cursorright | navright | dpadright | menuright | keyright | dirright | rightarrow
OK: ok | enter | select | center | confirm | okselect | enterok | okenter | selectenter | navok | dpadcenter | naventer | menuselect | menuenter | menuok | cursorenter | cursorok | selectok | arrowok | navselect | keyok | keyenter | set
BACK: back | return | backreturn | returnback | navreturn | navback | keyreturn | backexit | previousmenu
EXIT: exit | keyexit | menuexit | cancel | clear | quit | exitmenu | close
HOME: home | keyhome | smart | smarthub | homemenu | hub | smarttv | mainmenu
MENU: menu | keymenu | topmenu | popupmenu | setupmenu | osd | osdmenu
SETTINGS: settings | setup | tools | options | qmenu | quickmenu | option | amptmenu | function
INFO: info | display | i | information | disp | osdinfo | status | keyinfo | displayinfo | infodisplay
GUIDE: guide | epg | tvguide | keyguide | programguide
VOL_UP: volup | volumeup | volp | volplus | volumeplus | keyvolup | vup | mastervolumeup | mastervolup | volinc | volumeincrease | louder | volumup | volu | voluup
VOL_DOWN: voldown | volumedown | volm | volminus | volumeminus | keyvoldown | voldn | volumedn | vdown | mastervolumedown | mastervoldown | voldec | volumedecrease | quieter | volumdown | vold | vdn | volumndown
MUTE: mute | keymute | muting | volmute | volumemute | mutetoggle | audiomute | volumemutetoggle
CH_UP: chup | channelup | chnext | chplus | channelplus | programup | progup | prup | pup | keychup | keychannelup | chanup | channelnext | nextchannel | pageup | chanelup | presetup | programplus
CH_DOWN: chdown | channeldown | chprev | chminus | channelminus | programdown | progdown | prdown | pdown | keychdown | keychanneldown | chandown | chdn | channeldn | channelprev | prevchannel | pagedown | chaneldown | presetdown | programminus
N0: 0 | num0 | digit0 | key0 | number0 | n0 | button0 | zero | keypad0 | no0 | channel0
N1: 1 | num1 | digit1 | key1 | number1 | n1 | button1 | one | keypad1 | no1 | channel1
N2: 2 | num2 | digit2 | key2 | number2 | n2 | button2 | two | keypad2 | no2 | channel2
N3: 3 | num3 | digit3 | key3 | number3 | n3 | button3 | three | keypad3 | no3 | channel3
N4: 4 | num4 | digit4 | key4 | number4 | n4 | button4 | four | keypad4 | no4 | channel4
N5: 5 | num5 | digit5 | key5 | number5 | n5 | button5 | five | keypad5 | no5 | channel5
N6: 6 | num6 | digit6 | key6 | number6 | n6 | button6 | six | keypad6 | no6 | channel6
N7: 7 | num7 | digit7 | key7 | number7 | n7 | button7 | seven | keypad7 | no7 | channel7
N8: 8 | num8 | digit8 | key8 | number8 | n8 | button8 | eight | keypad8 | no8 | channel8
N9: 9 | num9 | digit9 | key9 | number9 | n9 | button9 | nine | keypad9 | no9 | channel9
RED: red | colorred | keyred | redbutton | ared | fred | btnred | r
GREEN: green | colorgreen | keygreen | greenbutton | btngreen | g
YELLOW: yellow | coloryellow | keyyellow | yellowbutton | btnyellow | y
BLUE: blue | colorblue | keyblue | bluebutton | btnblue | b
PLAY: play | keyplay | start
PAUSE: pause | keypause | freeze | still
PLAY_PAUSE: playpause | pauseplay | playpausetoggle | keyplaypause
STOP: stop | keystop
REWIND: rewind | rew | fastback | rw | fastrewind | keyrewind | backward | fbw | frwd | fastbackward | reverse | fr | scanback
FORWARD: fastforward | ff | fwd | fastfwd | forward | fastfoward | fastforwar | keyff | ffwd | fforward | fastfo | scanforward | fastforwa
PREV: prev | previous | skipback | skipprev | trackprev | prevtrack | previoustrack | skipbackward | chapterprev | skipdown | trackback | skipprevious | skipreverse | chapterdown | trackdown | trackprevious | last
NEXT: next | skip | skipforward | skipnext | tracknext | nexttrack | chapternext | skipup | trackforward | skipfwd | chapterup | trackup
RECORD: record | rec | keyrec
EJECT: eject | openclose | open | opencloseeject | ejecttray | tray
SUBTITLE: subtitle | subtitles | subt | sub | cc | caption | captions | closedcaption | subtitleonoff
AUDIO: audio | lang | language | mts | sap | audiotrack | dual | audiolanguage | soundtrack
TELETEXT: teletext | text | ttx | txt | ttxmix | teletxt
ASPECT: aspect | zoom | psize | ratio | aspectratio | pictureformat | wide | picturesize | screenformat | format
SLEEP: sleep | sleeptimer | keysleep
HDMI1: hdmi1 | inputhdmi1 | hdmi01 | sourcehdmi1
HDMI2: hdmi2 | inputhdmi2 | hdmi02 | sourcehdmi2
HDMI3: hdmi3 | inputhdmi3 | hdmi03 | sourcehdmi3
HDMI4: hdmi4 | inputhdmi4 | hdmi04 | sourcehdmi4
NETFLIX: netflix
YOUTUBE: youtube
PRIME: primevideo | amazon | prime | amazonprime | amazonprimevideo
APPS: apps | app | myapps
BASS_UP: bassup | bassplus | subup | subwooferup | subwooferplus | subplus | wooferup
BASS_DOWN: bassdown | bassminus | bassdn | subdown | subwooferdown | subwooferminus | subminus | wooferdown
BLUETOOTH: bluetooth | bt
SPEED_UP: speedup | fanspeedup | speedplus | fanup | fanplus | fanspeedplus | fanfaster | faster
SPEED_DOWN: speeddown | fanspeeddown | speedminus | fandown | fanminus | fanspeedminus | fanslower | slower
SPEED: speed | fanspeed | fan | wind | windspeed | airspeed
SWING: swing | oscillate | rotate | oscillation | osc | swingonoff | fanswing | rotation
TIMER: timer | timeronoff | timerset | settimer | time
MODE: mode | windmode | modes
TEMP_UP: tempup | temperatureup | tempplus | temperatureplus | tup | heatup
TEMP_DOWN: tempdown | temperaturedown | tempminus | temperatureminus | tdown | heatdown
LIGHT: light | lamp | lighttoggle | lightonoff | led | lights
BRIGHT_UP: brightnessup | brightup | brighter | brightnessplus | brightplus | dimup | lightup | brup | lightbrighter | brightnes up | brightness+
BRIGHT_DOWN: brightnessdown | brightdown | dimmer | brightnessminus | brightminus | dimdown | lightdown | brdown | dim | lightdimmer | darker | brightnessdn
WHITE: white | w | colorwhite
FLASH: flash
STROBE: strobe
FADE: fade
SMOOTH: smooth
DOCK: dock | home base | homebase | return to base | charge | recharge | charging | go home
FIND: find | locate | find robot
"""
