#!/usr/bin/env python3
"""Generate the checked-in Xcode project using only Python's standard library."""
import hashlib
import json
import subprocess
from pathlib import Path
ROOT = Path(__file__).resolve().parent
objects = {}
previous = {}
project_file = ROOT/'Lumi.xcodeproj/project.pbxproj'
if project_file.exists():
    parsed = subprocess.run(['plutil','-convert','json','-o','-',str(project_file)],capture_output=True)
    if parsed.returncode == 0: previous = json.loads(parsed.stdout).get('objects', {})
def uid(name): return hashlib.sha256(name.encode()).hexdigest()[:24].upper()
def add(object_name, **value):
    key=uid(object_name); objects[key]=value; return key
def q(value):
    if isinstance(value,dict): return '{ '+ ' '.join(f'{q(k)} = {q(v)};' for k,v in value.items())+' }'
    if isinstance(value,list): return '( '+ ', '.join(q(v) for v in value)+' )'
    return json.dumps(str(value),ensure_ascii=False)
sources=[]; resources=[]; children=[]
for path in sorted((ROOT/'Lumi').rglob('*')):
    if path.suffix not in ('.swift','.xcprivacy','.xcassets','.js') or any(p.suffix=='.xcassets' for p in path.parents): continue
    relative=str(path.relative_to(ROOT))
    kind={'.swift':'sourcecode.swift','.xcprivacy':'text.xml','.xcassets':'folder.assetcatalog','.js':'sourcecode.javascript'}[path.suffix]
    ref=add(relative,isa='PBXFileReference',lastKnownFileType=kind,path=relative,sourceTree='<group>')
    children.append(ref)
    build=add(relative+'build',isa='PBXBuildFile',fileRef=ref)
    (sources if path.suffix=='.swift' else resources).append(build)
product=add('product',isa='PBXFileReference',explicitFileType='wrapper.application',includeInIndex='0',path='Lumi.app',sourceTree='BUILT_PRODUCTS_DIR')
products=add('products',isa='PBXGroup',children=[product],name='Products',sourceTree='<group>')
main=add('main',isa='PBXGroup',children=children+[products],sourceTree='<group>')
sourcephase=add('sources',isa='PBXSourcesBuildPhase',buildActionMask='2147483647',files=sources,runOnlyForDeploymentPostprocessing='0')
resourcephase=add('resources',isa='PBXResourcesBuildPhase',buildActionMask='2147483647',files=resources,runOnlyForDeploymentPostprocessing='0')
frameworks=add('frameworks',isa='PBXFrameworksBuildPhase',buildActionMask='2147483647',files=[],runOnlyForDeploymentPostprocessing='0')
projectconfigs=[]; targetconfigs=[]
for mode in ['Debug','Release']:
    projectconfigs.append(add('project'+mode,isa='XCBuildConfiguration',name=mode,buildSettings={'SDKROOT':'iphoneos','IPHONEOS_DEPLOYMENT_TARGET':'27.0','SWIFT_VERSION':'5.0','CLANG_ENABLE_MODULES':'YES','SWIFT_STRICT_CONCURRENCY':'targeted','DEBUG_INFORMATION_FORMAT':'dwarf' if mode=='Debug' else 'dwarf-with-dsym','SWIFT_OPTIMIZATION_LEVEL':'-Onone' if mode=='Debug' else '-O','SWIFT_ACTIVE_COMPILATION_CONDITIONS':'DEBUG' if mode=='Debug' else ''}))
    targetconfigs.append(add('target'+mode,isa='XCBuildConfiguration',name=mode,buildSettings={'PRODUCT_NAME':'Lumi','PRODUCT_BUNDLE_IDENTIFIER':'club.netcraze.lumi.ios','INFOPLIST_FILE':'Lumi/Info.plist','GENERATE_INFOPLIST_FILE':'NO','MARKETING_VERSION':'0.2.0','CURRENT_PROJECT_VERSION':'2','TARGETED_DEVICE_FAMILY':'1,2','CODE_SIGN_STYLE':'Automatic','ASSETCATALOG_COMPILER_APPICON_NAME':'AppIcon','ENABLE_USER_SCRIPT_SANDBOXING':'YES','SWIFT_EMIT_LOC_STRINGS':'YES','LD_RUNPATH_SEARCH_PATHS':['$(inherited)','@executable_path/Frameworks']}))
pcl=add('projectconfiglist',isa='XCConfigurationList',buildConfigurations=projectconfigs,defaultConfigurationIsVisible='0',defaultConfigurationName='Release')
tcl=add('targetconfiglist',isa='XCConfigurationList',buildConfigurations=targetconfigs,defaultConfigurationIsVisible='0',defaultConfigurationName='Release')
target=add('target',isa='PBXNativeTarget',buildConfigurationList=tcl,buildPhases=[sourcephase,frameworks,resourcephase],buildRules=[],dependencies=[],name='Lumi',productName='Lumi',productReference=product,productType='com.apple.product-type.application')
uitestref=add('uitestfile',isa='PBXFileReference',lastKnownFileType='sourcecode.swift',path='LumiUITests/LumiUITests.swift',sourceTree='<group>')
objects[main]['children'].append(uitestref)
uibuild=add('uitestbuild',isa='PBXBuildFile',fileRef=uitestref)
uiphase=add('uitestsources',isa='PBXSourcesBuildPhase',buildActionMask='2147483647',files=[uibuild],runOnlyForDeploymentPostprocessing='0')
uiproduct=add('uitestproduct',isa='PBXFileReference',explicitFileType='wrapper.cfbundle',includeInIndex='0',path='LumiUITests.xctest',sourceTree='BUILT_PRODUCTS_DIR')
objects[products]['children'].append(uiproduct)
uiconfigs=[add('uitest'+mode,isa='XCBuildConfiguration',name=mode,buildSettings={'PRODUCT_NAME':'LumiUITests','PRODUCT_BUNDLE_IDENTIFIER':'club.netcraze.lumi.ios.uitests','GENERATE_INFOPLIST_FILE':'YES','CODE_SIGN_STYLE':'Automatic','TEST_TARGET_NAME':'Lumi','TARGETED_DEVICE_FAMILY':'1,2'}) for mode in ['Debug','Release']]
uicl=add('uitestconfiglist',isa='XCConfigurationList',buildConfigurations=uiconfigs,defaultConfigurationIsVisible='0',defaultConfigurationName='Release')
proxy=add('proxy',isa='PBXContainerItemProxy',containerPortal=uid('project'),proxyType='1',remoteGlobalIDString=target,remoteInfo='Lumi')
dep=add('testdependency',isa='PBXTargetDependency',target=target,targetProxy=proxy)
uitarget=add('uitarget',isa='PBXNativeTarget',buildConfigurationList=uicl,buildPhases=[uiphase],buildRules=[],dependencies=[dep],name='LumiUITests',productName='LumiUITests',productReference=uiproduct,productType='com.apple.product-type.bundle.ui-testing')
project=add('project',isa='PBXProject',attributes={'BuildIndependentTargetsInParallel':'YES','LastUpgradeCheck':'2720'},buildConfigurationList=pcl,compatibilityVersion='Xcode 14.0',developmentRegion='ru',hasScannedForEncodings='0',knownRegions=['ru','en','Base'],mainGroup=main,productRefGroup=products,projectDirPath='',projectRoot='',targets=[target,uitarget])
for name, value in objects.items():
    old = previous.get(name, {})
    if value.get('isa') == 'XCBuildConfiguration':
        value['buildSettings'].update(old.get('buildSettings', {}))
        if 'MARKETING_VERSION' in value['buildSettings']:
            value['buildSettings'].update(MARKETING_VERSION='0.2.0',CURRENT_PROJECT_VERSION='2')
    if value.get('isa') == 'PBXProject':
        value['attributes'].update(old.get('attributes', {}))
content='// !$*UTF8*$!\n'+q({'archiveVersion':'1','classes':{},'objectVersion':'56','objects':objects,'rootObject':project})+'\n'
(ROOT/'Lumi.xcodeproj/project.pbxproj').write_text(content)
(ROOT/'Lumi.xcodeproj/xcshareddata/xcschemes/Lumi.xcscheme').write_text(f'''<?xml version="1.0" encoding="UTF-8"?>
<Scheme LastUpgradeVersion="2720" version="1.3"><BuildAction parallelizeBuildables="YES" buildImplicitDependencies="YES"><BuildActionEntries><BuildActionEntry buildForTesting="YES" buildForRunning="YES" buildForProfiling="YES" buildForArchiving="YES" buildForAnalyzing="YES"><BuildableReference BuildableIdentifier="primary" BlueprintIdentifier="{target}" BuildableName="Lumi.app" BlueprintName="Lumi" ReferencedContainer="container:Lumi.xcodeproj"/></BuildActionEntry></BuildActionEntries></BuildAction><TestAction buildConfiguration="Debug" selectedDebuggerIdentifier="Xcode.DebuggerFoundation.Debugger.LLDB" selectedLauncherIdentifier="Xcode.IDEFoundation.Launcher.LLDB"><Testables><TestableReference skipped="NO"><BuildableReference BuildableIdentifier="primary" BlueprintIdentifier="{uitarget}" BuildableName="LumiUITests.xctest" BlueprintName="LumiUITests" ReferencedContainer="container:Lumi.xcodeproj"/></TestableReference></Testables></TestAction><LaunchAction buildConfiguration="Debug" selectedDebuggerIdentifier="Xcode.DebuggerFoundation.Debugger.LLDB" selectedLauncherIdentifier="Xcode.IDEFoundation.Launcher.LLDB" launchStyle="0" useCustomWorkingDirectory="NO" ignoresPersistentStateOnLaunch="NO" debugServiceExtension="internal" allowLocationSimulation="YES"><BuildableProductRunnable runnableDebuggingMode="0"><BuildableReference BuildableIdentifier="primary" BlueprintIdentifier="{target}" BuildableName="Lumi.app" BlueprintName="Lumi" ReferencedContainer="container:Lumi.xcodeproj"/></BuildableProductRunnable></LaunchAction><ProfileAction buildConfiguration="Release" shouldUseLaunchSchemeArgsEnv="YES" savedToolIdentifier="" useCustomWorkingDirectory="NO" debugDocumentVersioning="YES"/><AnalyzeAction buildConfiguration="Debug"/><ArchiveAction buildConfiguration="Release" revealArchiveInOrganizer="YES"/></Scheme>''')
print('Generated Lumi.xcodeproj')
